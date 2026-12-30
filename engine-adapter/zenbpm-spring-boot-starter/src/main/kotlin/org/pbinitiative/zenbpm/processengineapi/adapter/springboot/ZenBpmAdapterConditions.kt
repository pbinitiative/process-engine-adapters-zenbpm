/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.task.UserTaskDeliveryStrategy
import org.springframework.boot.autoconfigure.condition.ConditionMessage
import org.springframework.boot.autoconfigure.condition.ConditionOutcome
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.autoconfigure.condition.SpringBootCondition
import org.springframework.boot.context.properties.bind.BindException
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.core.type.AnnotatedTypeMetadata
import kotlin.reflect.KClass

/** Matches when the adapter is switched on with [ZenBpmAdapterProperties.enabled]. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@ConditionalOnBooleanProperty("${ZenBpmAdapterProperties.PREFIX}.enabled")
annotation class ConditionalOnZenBpmAdapterEnabled

/** Matches when the adapter is switched on and delivers service tasks with this strategy, for a delivery of the application's own as well. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@ConditionalOnZenBpmAdapterEnabled
@Conditional(OnServiceTaskDeliveryStrategy::class)
annotation class ConditionalOnServiceTaskDeliveryStrategy(val value: ServiceTaskDeliveryStrategy)

/** Matches when the adapter is switched on and delivers user tasks with this strategy, for a delivery of the application's own as well. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@ConditionalOnZenBpmAdapterEnabled
@Conditional(OnUserTaskDeliveryStrategy::class)
annotation class ConditionalOnUserTaskDeliveryStrategy(val value: UserTaskDeliveryStrategy)

/** Binds the one property, so that every spelling Spring Boot accepts for the strategy counts here as well. */
internal abstract class OnDeliveryStrategy<T : Enum<T>>(private val annotation: KClass<out Annotation>, private val property: String, private val type: KClass<T>) :
  SpringBootCondition() {

  override fun getMatchOutcome(context: ConditionContext, metadata: AnnotatedTypeMetadata): ConditionOutcome {
    val wanted = metadata.getAnnotationAttributes(annotation.java.name)?.get("value")
    // A value that is no strategy is reported when the properties are bound, with its origin and the values there are.
    val chosen = try {
      Binder.get(context.environment).bind(property, type.java).orElse(null)
    } catch (e: BindException) {
      null
    }
    return ConditionOutcome(chosen == wanted, ConditionMessage.forCondition(annotation.java, "($wanted)").because("'$property' is $chosen"))
  }
}

internal class OnServiceTaskDeliveryStrategy :
  OnDeliveryStrategy<ServiceTaskDeliveryStrategy>(ConditionalOnServiceTaskDeliveryStrategy::class, ServiceTaskDeliveryStrategy.PROPERTY, ServiceTaskDeliveryStrategy::class)

internal class OnUserTaskDeliveryStrategy :
  OnDeliveryStrategy<UserTaskDeliveryStrategy>(ConditionalOnUserTaskDeliveryStrategy::class, UserTaskDeliveryStrategy.PROPERTY, UserTaskDeliveryStrategy::class)
