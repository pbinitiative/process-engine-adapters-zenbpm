/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import net.bytebuddy.jar.asm.ClassReader
import net.bytebuddy.jar.asm.ClassVisitor
import net.bytebuddy.jar.asm.MethodVisitor
import net.bytebuddy.jar.asm.Opcodes
import net.bytebuddy.jar.asm.Type
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalEngine.Companion.answering
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Page
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readLines

/** What holds for every method of the client, and what it does before anything is sent. The answers are [ZenBpmRestClientIT]'s. */
internal class ZenBpmRestClientTest {

  @Test
  fun `every method of the client is among the calls of the tests`() {
    assertThat(ClientCalls.all.map { it.method }.toSet()).isEqualTo(ClientCalls.methods())
  }

  @Test
  fun `every method of the client is tested with an engine`() {
    assertThat(callsOfEngineTests()).containsAll(ClientCalls.methods())
  }

  /** The methods of the client the compiled engine tests call, as [ClientCalls.methods] writes them. The source does not tell overloads apart. */
  private fun callsOfEngineTests(): Set<String> {
    val client = Type.getInternalName(ZenBpmRestClient::class.java)
    val calls = mutableSetOf<String>()
    val classes = Path.of(ZenBpmRestClientIT::class.java.protectionDomain.codeSource.location.toURI())
    val tests = Files.walk(classes).use { files -> files.filter { Regex(".*IT(\\$.*)?\\.class").matches(it.name) }.toList() }
    tests.forEach { file ->
      ClassReader(file.readBytes()).accept(object : ClassVisitor(Opcodes.ASM9) {
        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?) =
          object : MethodVisitor(Opcodes.ASM9) {
            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
              if (owner != client) return
              // A call that leaves out a parameter goes to a static method of its own, which has the client in front.
              val parameters = Type.getArgumentTypes(descriptor).drop(if (name.endsWith("\$default")) 1 else 0)
              calls += "${name.removeSuffix("\$default")}(${parameters.firstOrNull()?.className?.substringAfterLast('.').orEmpty()})"
            }
          }
      }, 0)
    }
    return calls
  }

  @Test
  fun `an instance and a start have to name their tokens, and a start at an element and a list need not`() {
    val instance = """{"key":1,"processDefinitionKey":2,"version":1,"createdAt":"2026-01-01T00:00:00Z","state":"active","processType":"default","variables":{}}"""
    LocalEngine(answering(200, instance)).use { engine ->
      engine.withClient { client ->
        assertThatThrownBy { client.instance(1) }.isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("activeElementInstances")
        listOf({ client.startInstance("p") }, { client.startInstance(2) }).forEach { start ->
          assertThatThrownBy { start() }.isInstanceOf(ZenBpmException.OutcomeUnknown::class.java).hasMessageContaining("activeElementInstances")
        }
        assertThat(client.startInstanceAt(2, listOf("task")).activeElementInstances).isNull()
      }
    }
    LocalEngine(answering(200, """{"partitions":[{"items":[$instance],"totalCount":1}],"totalCount":1}""")).use { engine ->
      assertThat(engine.withClient { it.instances(InstanceFilter()) }.items.single().activeElementInstances).isNull()
    }
  }

  @Test
  fun `every call exists in the engine's api, with its method`() {
    val contract = contract()

    val (system, api) = requests().partition { it.startsWith("GET /system/") }

    assertThat(api).isNotEmpty().allSatisfy { request ->
      assertThat(contract).describedAs(request).anyMatch { it.matches(request) }
    }
    // They are in the engine's system.yaml, of which there is no copy.
    assertThat(system).containsExactlyInAnyOrder("GET /system/status", "GET /system/health/ready")
  }

  @Test
  fun `every call goes where the table of the tests says, with the fixed headers`() {
    val headers = mapOf("Authorization" to "Bearer token", "X-Tenant" to "a")
    ClientCalls.all.forEach { call ->
      LocalEngine(answering(200, "{}")).use { engine ->
        engine.withClient(headers) { client -> runCatching { call.send(client) } }

        val request = engine.requests.single()
        assertThat("${request.method} ${request.path}").isEqualTo(call.request)
        assertThat(request.headers).containsEntry("Authorization", listOf("Bearer token")).containsEntry("X-tenant", listOf("a"))
          .containsEntry("Accept", listOf("application/json"))
      }
    }
  }

  @Test
  fun `the path of a proxy stays in front`() {
    LocalEngine(answering(204)).use { engine ->
      ZenBpmRestClient(ZenBpmClientConfiguration("${engine.address}/zen/", "localhost:1", "client")).use { it.completeJob(1) }

      assertThat(engine.requests.single().path).isEqualTo("/zen/v1/jobs/1/complete")
    }
  }

  /** The first byte of a TLS connection is the type of its first record, a handshake. */
  @Test
  fun `an https address is spoken to in TLS`() {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      val firstByte = CompletableFuture.supplyAsync { server.accept().use { it.getInputStream().read() } }
      ZenBpmRestClient(ZenBpmClientConfiguration("https://localhost:${server.localPort}", "localhost:1", "client")).use { client ->
        assertThatThrownBy { client.startInstance("p") }.isInstanceOf(ZenBpmException::class.java)
      }
      assertThat(firstByte.get()).isEqualTo(22)
    }
  }

  @Test
  fun `a filter is encoded, and what is not set is left out`() {
    LocalEngine(answering(404)).use { engine ->
      engine.withClient { client ->
        runCatching { client.jobs(JobFilter(type = "a&b c", state = JobState.ACTIVE), page = 2, size = 7) }
        runCatching { client.instances(InstanceFilter(businessKey = "ä=1", includeChildProcesses = true)) }
        runCatching { client.instances(InstanceFilter(createdFrom = Instant.parse("2026-01-02T03:04:05.678Z"), elementId = "to task")) }
      }

      assertThat(engine.requests.map { it.query }).containsExactly(
        "jobType=a%26b+c&state=active&sortBy=key&sortOrder=asc&page=2&size=7",
        "businessKey=%C3%A4%3D1&includeChildProcesses=true&sortBy=key&sortOrder=asc&page=1&size=100",
        "createdFrom=2026-01-02T03%3A04%3A05.678Z&activityId=to+task&sortBy=key&sortOrder=asc&page=1&size=100",
      )
    }
  }

  @Test
  fun `a request the engine would refuse is not sent`() {
    LocalEngine(answering(200, "{}")).use { engine ->
      engine.withClient { client ->
        listOf<() -> Any?>(
          { client.jobs(JobFilter(), page = 0) },
          { client.jobs(JobFilter(), size = 101) },
          { client.processDefinitions(size = 0) },
          { client.instances(InstanceFilter(), size = 101) },
          { client.incidents(1, size = 101) },
          { client.history(1, size = 1001) },
          { client.startInstanceAt(1, emptyList()) },
          { client.jobs(JobFilter(state = JobState.UNKNOWN)) },
          { client.instances(InstanceFilter(state = ProcessInstanceState.UNKNOWN)) },
          { client.failJob(1, JobFailure(retries = -1)) },
          { client.extendLock(1, Duration.ZERO, "client", 1) },
          { client.failJob(1, JobFailure(retryBackoff = Duration.ofSeconds(-1))) },
        ).forEach { assertThatThrownBy { it() }.isInstanceOf(IllegalArgumentException::class.java) }
      }

      assertThat(engine.requests).isEmpty()
    }
  }

  @Test
  fun `whether variables can be written is told without a request`() {
    LocalEngine(answering(204)).use { engine ->
      engine.withClient { client ->
        client.requireWritable(mapOf("a" to listOf(1, null)))
        assertThatThrownBy { client.requireWritable(mapOf("a" to Any())) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("[a]")
      }
      assertThat(engine.requests).isEmpty()
    }
  }

  @ParameterizedTest
  @CsvSource("PT0S, PT0S", "PT0.001S, PT1S", "PT1.5S, PT2S", "PT5M, PT300S")
  fun `a pause is sent in whole seconds and never shorter`(asked: Duration, sent: String) {
    LocalEngine(answering(204)).use { engine ->
      engine.withClient { it.failJob(1, JobFailure(message = "no", retryBackoff = asked, deliveryToken = 1)) }

      assertThat(engine.requests.single().body).isEqualTo("""{"message":"no","retryBackoff":"$sent","deliveryToken":1}""")
    }
  }

  @Test
  fun `a message without a body in its answer has no result`() {
    LocalEngine(answering(201)).use { engine ->
      assertThat(engine.withClient { it.publishMessage("m") }).isEqualTo(MessageResult())
    }
  }

  @Test
  fun `not ready is an answer, also from a proxy with a page of its own`() {
    LocalEngine(answering(503, """{"status":"down","reasons":["no leader"]}""")).use { engine ->
      assertThat(engine.withClient { it.ready() }.reasons).containsExactly("no leader")
    }
    LocalEngine(answering(503, """{"reasons":["Bearer my-token is refused"]}""")).use { engine ->
      assertThat(engine.withClient(mapOf("Authorization" to "Bearer my-token")) { it.ready() }.reasons).containsExactly("*** is refused")
    }
    LocalEngine(answering(503, "<html>")).use { engine ->
      val readiness = engine.withClient { it.ready() }
      assertThat(readiness.ready).isFalse()
      assertThat(readiness.reasons).isEmpty()
    }
  }

  @Test
  fun `a closed client sends nothing`() {
    LocalEngine(answering(204)).use { engine ->
      val client = engine.withClient { it }

      assertThatThrownBy { client.completeJob(1) }.isInstanceOf(IllegalStateException::class.java)
      assertThat(engine.requests).isEmpty()
    }
  }

  @Test
  fun `every page is read, and none after the last`() {
    val asked = mutableListOf<Int>()

    val items = everyPageOf(3) { asked += it }.toList()

    assertThat(items).containsExactly("1", "2", "3")
    assertThat(asked).containsExactly(1, 2, 3)
  }

  private fun everyPageOf(pages: Int, asked: (Int) -> Unit) =
    everyPage { number ->
      asked(number)
      Page(listOf("$number"), totalCount = 99, last = number == pages)
    }

  private fun requests(): List<String> = LocalEngine(answering(200, "{}")).use { engine ->
    engine.withClient { client -> ClientCalls.all.forEach { runCatching { it.send(client) } } }
    engine.requests.map { "${it.method} ${it.path}" }.distinct()
  }

  /** The operations of api.yaml: a path stands two spaces in, its methods four. */
  private fun contract(): List<Regex> {
    var path = ""
    return Path.of("src/main/zenbpm/api.yaml").readLines().dropWhile { it != "paths:" }.takeWhile { it != "components:" }.mapNotNull { line ->
      Regex("^ {2}(/\\S*):").find(line)?.let { path = it.groupValues[1] }
      Regex("^ {4}(get|post|put|patch|delete):").find(line)?.let { method ->
        val anyValue = path.split(Regex("\\{\\w+}")).joinToString("[^/]+") { Regex.escape(it) }
        Regex("${method.groupValues[1].uppercase()} /v1$anyValue")
      }
    }
  }
}
