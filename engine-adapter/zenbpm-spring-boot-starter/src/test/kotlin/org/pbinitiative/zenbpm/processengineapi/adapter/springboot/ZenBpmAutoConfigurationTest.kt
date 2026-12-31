/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import dev.bpmcrafters.processengineapi.correlation.SignalApi
import dev.bpmcrafters.processengineapi.decision.EvaluateDecisionApi
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskExecutionObserver
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mock
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ConcurrentSubscriptionRepository
import org.pbinitiative.zenbpm.processengineapi.adapter.task.PullUserTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSubscriptionListener
import org.springframework.beans.factory.BeanCurrentlyInCreationException
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration
import org.springframework.boot.test.context.FilteredClassLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.EnableScheduling
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import kotlin.reflect.KClass
import com.fasterxml.jackson.databind.ObjectMapper as ObjectMapper2
import com.fasterxml.jackson.databind.PropertyNamingStrategies as PropertyNamingStrategies2
import com.fasterxml.jackson.databind.json.JsonMapper as JsonMapper2

/** Which beans there are. No engine is asked. */
@ExtendWith(OutputCaptureExtension::class)
class ZenBpmAutoConfigurationTest {

  @Test
  fun `every API is there once, under a name like those of the other adapters`() {
    starterContext().run {
      assertThat(it).hasNotFailed()
      APIS.forEach { (name, api) -> assertThat(it.getBeanNamesForType(api.java)).describedAs("$api").containsExactly(name) }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["CUSTOM", "DISABLED"])
  fun `without a delivery of user tasks they can be completed and changed all the same`(strategy: String) {
    starterContext("user-tasks.delivery-strategy=$strategy").run {
      assertThat(it).hasNotFailed().doesNotHaveBean(RefreshableDelivery::class.java)
      assertThat(it).hasSingleBean(UserTaskCompletionApi::class.java).hasSingleBean(UserTaskModificationApi::class.java)
      assertThat(it).hasSingleBean(SubscribingServiceTaskDelivery::class.java)
    }
  }

  /** Both would be accepted otherwise, and wait for tasks that never come. */
  @Test
  fun `a subscription that can never receive a task is refused as the properties say`() {
    fun subscribing(property: String, type: TaskType, description: String): Throwable? {
      var refusal: Throwable? = null
      starterContext(property).run {
        refusal = runCatching { it.getBean(TaskSubscriptionApi::class.java).subscribe(type, description, { _, _ -> }) }.exceptionOrNull()
      }
      return refusal
    }

    assertThat(subscribing("user-tasks.delivery-strategy=DISABLED", TaskType.USER, "approve")).isInstanceOf(UnsupportedOperationException::class.java)
      .hasMessageContaining(adapterProperty("user-tasks.delivery-strategy"))
    assertThat(subscribing("user-tasks.job-types=approval", TaskType.EXTERNAL, "approval")).isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("'approval' is one of user tasks")
    assertThat(subscribing("user-tasks.job-types=approval", TaskType.EXTERNAL, "user-task-type")).isNull()
  }

  @Test
  fun `with a delivery of service tasks of the application's own there is no stream, and that delivery hears of the subscriptions`() {
    val heard = mutableListOf<TaskSubscriptionHandle>()

    starterContext("service-tasks.delivery-strategy=CUSTOM")
      .withBean("own-delivery", TaskSubscriptionListener::class.java, { TaskSubscriptionListener { subscription -> heard += subscription } })
      .run {
        assertThat(it).hasNotFailed().doesNotHaveBean(SubscribingServiceTaskDelivery::class.java).doesNotHaveBean(ZenBpmJobStream::class.java)
        assertThat(it).hasSingleBean(ServiceTaskCompletionApi::class.java).hasSingleBean(PullUserTaskDelivery::class.java)

        it.getBean(TaskSubscriptionApi::class.java).subscribeForTask(SubscribeForTaskCmd(emptyMap(), TaskType.EXTERNAL, "charge", null, { _, _ -> }, { })).get()
      }

    assertThat(heard.map { it.taskDescriptionKey }).containsExactly("charge")
  }

  @Test
  fun `a bean of the application's own takes the place of the adapter's`() {
    var runner = starterContext()
    val own = (APIS.values + listOf(SubscriptionRepository::class, VariablesConverter::class, RefreshableDelivery::class)).associateWith { mockOf(it) } +
      mapOf(ZenBpmClientConfiguration::class to ZenBpmClientConfiguration("http://own:1", "own:2", "own"))
    own.forEach { (type, bean) -> runner = runner.withOwn(type, bean) }

    runner.run {
      assertThat(it).hasNotFailed()
      own.forEach { (type, bean) -> assertThat(it.getBean(type.java)).describedAs("$type").isSameAs(bean) }
    }
  }

  @EnableScheduling
  private class WithScheduling

  /** What an application gets from Spring Boot must not depend on the adapter. */
  @Test
  fun `the adapter has no bean of a general type`() {
    starterContext().withUserConfiguration(WithScheduling::class.java).run {
      assertThat(it.getBeanNamesForType(Executor::class.java)).containsExactlyInAnyOrder("applicationTaskExecutor", "taskScheduler")
      assertThat(it.getBeanNamesForType(ExecutorService::class.java)).isEmpty()
      assertThat(it.getBeanNamesForType(TaskScheduler::class.java)).containsExactly("taskScheduler")
      assertThat(it.getBeanNamesForType(ObjectMapper::class.java)).containsExactly("jacksonJsonMapper")
      val types = it.beanDefinitionNames.filter { name -> name.startsWith("zenbpm-") }.map { name -> checkNotNull(it.getType(name)).name }
      assertThat(types).isNotEmpty().allMatch { type -> type.startsWith("org.pbinitiative.zenbpm.") || type.startsWith("dev.bpmcrafters.processengineapi.") }
    }
  }

  @Test
  fun `the variables go through the mapper of the application, and through one of the client's without it`() {
    val variables = mapOf("order" to Order("a"))
    val snakeCase3 = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build()
    val snakeCase2 = JsonMapper2.builder().propertyNamingStrategy(PropertyNamingStrategies2.SNAKE_CASE).build()
    val camel = """{"order":{"orderId":"a"}}"""
    val snake = """{"order":{"order_id":"a"}}"""
    val converter = object : VariablesConverter {
      override fun toJson(variables: Map<String, Any?>) = "own"
      override fun fromJson(json: String) = emptyMap<String, Any?>()
      override fun <T : Any> fromJson(json: String, type: Class<T>): T? = null
    }

    // Spring Boot's own, of Jackson 3
    assertConverted(starterContext(), Jackson3VariablesConverter::class, variables, camel)
    assertConverted(starterContext().withPropertyValues("spring.jackson.property-naming-strategy=SNAKE_CASE"), Jackson3VariablesConverter::class, variables, snake)
    assertConverted(starterContext().withOwn(JsonMapper::class, snakeCase3), Jackson3VariablesConverter::class, variables, snake)
    // Jackson 2 counts only without a mapper of Jackson 3
    assertConverted(starterContext().withOwn(ObjectMapper2::class, snakeCase2), Jackson3VariablesConverter::class, variables, camel)
    assertConverted(
      starterContext(without = setOf(JacksonAutoConfiguration::class)).withClassLoader(FilteredClassLoader("tools.jackson")).withOwn(ObjectMapper2::class, snakeCase2), JACKSON_2, variables, snake
    )
    // neither, and two of which none is the one
    assertConverted(starterContext(without = setOf(JacksonAutoConfiguration::class, Jackson2AutoConfiguration::class)), JACKSON_2, variables, camel)
    assertConverted(
      starterContext()
        .withBean("one", JsonMapper::class.java, { snakeCase3 }).withBean("two", JsonMapper::class.java, { snakeCase3 }),
      JACKSON_2, variables, camel
    )
    // one of the application's own comes before all
    assertConverted(starterContext().withOwn(VariablesConverter::class, converter), converter::class, variables, "own")
  }

  private fun assertConverted(runner: ApplicationContextRunner, type: KClass<*>, variables: Map<String, Any?>, json: String) {
    runner.run {
      assertThat(it).hasNotFailed()
      val converter = it.getBean(VariablesConverter::class.java)
      assertThat(converter).isInstanceOf(type.java)
      assertThat(converter.toJson(variables)).isEqualTo(json)
    }
  }

  @Test
  fun `the start says how the engine is reached, and no value of a header`(output: CapturedOutput) {
    starterContext("engine.client-id=me", "engine.headers.X-Api-Key=swordfish").run { assertThat(it).hasNotFailed() }

    assertThat(output.all.lines().filter { "PROCESS-ENGINE-ZENBPM-400" in it }).singleElement().asString()
      .contains("http://localhost:8080", "localhost:9090", "me", "X-Api-Key", "Jackson3VariablesConverter").doesNotContain("swordfish")
    assertThat(output.all).doesNotContain("swordfish")
  }

  @Test
  fun `the application can start with lazy initialisation`() {
    starterContext().withInitializer { it.addBeanFactoryPostProcessor(LazyInitializationBeanFactoryPostProcessor()) }.run {
      assertThat(it).hasNotFailed()
      APIS.values.forEach { api -> assertThat(it.getBean(api.java)).isNotNull() }
    }
  }

  private class CompletingObserver(val completion: ServiceTaskCompletionApi) : TaskExecutionObserver

  private class LateObserver(val completion: ObjectProvider<ServiceTaskCompletionApi>) : TaskExecutionObserver

  /** The completion is made with the observers, so an observer that wants it has to ask for it later. */
  @Test
  fun `an observer can have the completion of tasks, if it asks for it later`() {
    starterContext().withBean(CompletingObserver::class.java).run {
      assertThat(it).hasFailed()
      assertThat(it.startupFailure).hasRootCauseInstanceOf(BeanCurrentlyInCreationException::class.java)
    }
    starterContext().withBean(LateObserver::class.java).run {
      assertThat(it).hasNotFailed()
      assertThat(it.getBean(LateObserver::class.java).completion.getObject()).isNotNull()
    }
  }

  @Test
  fun `what is configured for the commands reaches them`() {
    LocalEngine(status = 404).use { engine ->
      starterContext("engine.rest-address=${engine.address}", "correlation.retry-window=2s", "service-tasks.retry-timeout-in-seconds=77").run {
        val message = it.getBean(CorrelationApi::class.java).correlateMessage(CorrelateMessageCmd("paid", emptyMap(), Correlation.withKey("a"), emptyMap()))
        val failure = it.getBean(ServiceTaskCompletionApi::class.java).failTask(FailTaskCmd("1", "late", null))
        message.failure()
        failure.failure()
      }
      assertThat(engine.requests.filter { "messages" in it.first }).hasSizeGreaterThan(1)
      assertThat(engine.requests.single { "fail" in it.first }.second).contains("77")
    }
    // Nobody listens there. With the default the command would be repeated for half a minute.
    starterContext("engine.rest-address=http://localhost:1", "engine.command-retry-time=0s").run {
      val command = it.getBean(ServiceTaskCompletionApi::class.java).completeTask(CompleteTaskCmd("1"))
      assertThat(command.failure(within = Duration.ofSeconds(10))).isInstanceOf(ZenBpmException.Unavailable::class.java)
    }
  }

  /** The answer comes while the context closes. If the client went first, the outcome of the command would not be known. */
  @Test
  fun `a command that is under way is answered before the client goes`() {
    LocalEngine(held = true).use { engine ->
      lateinit var answer: CompletableFuture<*>
      starterContext("engine.rest-address=${engine.address}").run {
        answer = it.getBean(EngineCommands::class.java).execute(StartProcessByDefinitionCmd("p"), {}) { call { ready() } }
        engine.awaitRequest()
        engine.answerIn(Duration.ofSeconds(1))
      }
      assertThat(answer).isCompleted()
    }
  }

  private fun mockOf(type: KClass<*>): Any = mock(type.java)

  @Suppress("UNCHECKED_CAST")
  private fun ApplicationContextRunner.withOwn(type: KClass<*>, bean: Any): ApplicationContextRunner =
    withBean("own-${type.simpleName}", type.java as Class<Any>, { bean })

  @Suppress("unused")
  private class Order(val orderId: String)

  private companion object {
    val JACKSON_2 = JacksonVariablesConverter::class
    val APIS: Map<String, KClass<*>> = mapOf(
      "zenbpm-start-process-api" to StartProcessApi::class,
      "zenbpm-correlation-api" to CorrelationApi::class,
      "zenbpm-signal-api" to SignalApi::class,
      "zenbpm-deploy-api" to DeploymentApi::class,
      "zenbpm-evaluate-decision-api" to EvaluateDecisionApi::class,
      "zenbpm-task-subscription-api" to TaskSubscriptionApi::class,
      "zenbpm-service-task-completion" to ServiceTaskCompletionApi::class,
      "zenbpm-user-task-completion" to UserTaskCompletionApi::class,
      "zenbpm-user-task-modification" to UserTaskModificationApi::class,
    )
  }
}
