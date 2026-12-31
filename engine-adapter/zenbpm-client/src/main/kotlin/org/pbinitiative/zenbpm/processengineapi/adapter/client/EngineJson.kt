/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonRawValue
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.annotation.Nulls
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.BeanDescription
import com.fasterxml.jackson.databind.DeserializationConfig
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonMappingException
import com.fasterxml.jackson.databind.KeyDeserializer
import com.fasterxml.jackson.databind.MapperFeature
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.jsontype.TypeDeserializer
import com.fasterxml.jackson.databind.module.SimpleDeserializers
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.type.MapType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionOutput
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EvaluatedDecision
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Page
import java.io.IOException
import java.io.StringWriter
import java.time.Instant

/**
 * The JSON of the engine's REST API. Its mapper is the client's own, and nobody can configure it, see decision 44 in the
 * repository's DECISIONS.md. Every `Map<String, Any?>` in an answer holds variables, and goes through [variables] when it is asked for, see [LateVariables].
 *
 * A field the adapter does not know is ignored, because the engine adds some between releases. A field the contract promises and
 * the answer lacks is an [UnreadableAnswer], and never becomes `0` or `null`: a key of `0` would be used in the next call.
 */
internal class EngineJson(private val variables: VariablesConverter) {

  private val mapper: JsonMapper = JsonMapper.builder(jsonOfAnySize())
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
    // a key with a fraction or in quotes is no key
    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
    // a state a newer engine adds must not take the rest of a page with it
    .enable(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE)
    // Kotlin's types say that a list has no empty place, and Jackson does not know them. Variables are not read by this mapper.
    .defaultSetterInfo(JsonSetter.Value.forContentNulls(Nulls.FAIL))
    .addModule(SimpleModule().apply { setDeserializers(EngineDeserializers(variables)) })
    .build()

  /** A request with [fields] as they are named in `api.yaml`. One that is `null` is left out. */
  fun write(vararg fields: Pair<String, Any?>): String =
    mapper.writeValueAsString(fields.filter { it.second != null }.toMap())

  /** Variables as one field of a request. */
  fun variables(variables: Map<String, Any?>): RawJson = RawJson(this.variables.toJson(variables))

  fun <T : Any> read(json: String, type: Class<T>): T = parse(json) { mapper.readValue(json, type) }

  /** A page of a list that has one page for the whole engine. */
  fun <T : Any> readPage(json: String, item: Class<T>, page: Int, size: Int): Page<T> = parse(json) {
    val read: FlatPage<T> = mapper.readValue(json, mapper.typeFactory.constructParametricType(FlatPage::class.java, item))
    Page(read.items, read.totalCount, isLast(read.items.size, read.totalCount, page, size))
  }

  /** A page of a list the engine reads from each of its partitions: each answers with this page of its own items. */
  fun <T : Any> readPartitionedPage(json: String, item: Class<T>, page: Int, size: Int): Page<T> = parse(json) {
    val read: PartitionedPage<T> = mapper.readValue(json, mapper.typeFactory.constructParametricType(PartitionedPage::class.java, item))
    Page(
      items = read.partitions.flatMap { it.items },
      totalCount = read.totalCount,
      last = read.partitions.all { isLast(it.items.size, it.totalCount, page, size) },
    )
  }

  fun readDecision(json: String): DecisionResult = parse(json) {
    val read: DecisionAnswer = mapper.readValue(json, DecisionAnswer::class.java)
    // The contract has the decision that was asked for in front of those it requires.
    val decision = read.evaluatedDecisions.firstOrNull() ?: throw UnreadableAnswer("'evaluatedDecisions' is empty")
    DecisionResult(read.decisionInstanceKey, decision.toEvaluatedDecision(), DecisionOutput(read.decisionOutput.text, variables))
  }

  // A short page is the last one as well: the total may have grown since the page before.
  private fun isLast(items: Int, totalCount: Long, page: Int, size: Int) = items < size || page.toLong() * size >= totalCount

  // What a converter of the application's throws arrives as a JsonMappingException as well, with the field it was asked for.
  // Jackson does not say which field was null. Kotlin's check at the start of the constructor does, in the last word of its text.
  private fun JsonMappingException.nullField() =
    (cause as? NullPointerException)?.message?.let { ": '${it.substringAfterLast(' ')}' is null" }.orEmpty()

  private fun <T : Any> parse(json: String, read: () -> T?): T = try {
    read() ?: throw UnreadableAnswer("it is null")
  } catch (e: UnreadableAnswer) {
    throw e
  } catch (e: JsonMappingException) {
    throw UnreadableAnswer("${e.javaClass.simpleName} at '${e.path.joinToString(".") { it.fieldName ?: it.index.toString() }}'" + e.nullField())
  } catch (e: IOException) {
    throw UnreadableAnswer(if (json.isBlank()) "it is empty" else e.javaClass.simpleName)
  }
}

/** An answer arrived and is not what `api.yaml` promises. Says where, and quotes nothing: the answer holds the application's data. */
internal class UnreadableAnswer(reason: String) : RuntimeException(reason)

/** A piece of JSON that is passed on as it is. */
@JsonDeserialize(using = RawJsonDeserializer::class)
internal class RawJson(@get:JsonValue @get:JsonRawValue val text: String)

internal class RawJsonDeserializer : JsonDeserializer<RawJson>() {

  override fun deserialize(parser: JsonParser, context: DeserializationContext) = RawJson(parser.currentStructure())

  override fun getNullValue(context: DeserializationContext) = RawJson("null")
}

private class VariablesDeserializer(private val variables: VariablesConverter) : JsonDeserializer<Map<String, Any?>>() {

  override fun deserialize(parser: JsonParser, context: DeserializationContext) = LateVariables(parser.currentStructure(), variables)
}

private object InstantDeserializer : JsonDeserializer<Instant>() {

  override fun deserialize(parser: JsonParser, context: DeserializationContext): Instant = Instant.parse(parser.text)
}

private class EngineDeserializers(private val variables: VariablesConverter) : SimpleDeserializers() {

  init {
    addDeserializer(Instant::class.java, InstantDeserializer)
  }

  override fun findMapDeserializer(
    type: MapType,
    config: DeserializationConfig,
    beanDesc: BeanDescription,
    keyDeserializer: KeyDeserializer?,
    elementTypeDeserializer: TypeDeserializer?,
    elementDeserializer: JsonDeserializer<*>?,
  ): JsonDeserializer<*>? = if (type.contentType.hasRawClass(Any::class.java)) VariablesDeserializer(variables) else null
}

/** The values in a JSON list or object, each as the JSON it is. */
internal fun jsonValues(json: String): List<String> {
  val factory = jsonOfAnySize()
  return factory.createParser(json).use { parser ->
    val end = if (parser.nextToken() == JsonToken.START_ARRAY) JsonToken.END_ARRAY else JsonToken.END_OBJECT
    buildList {
      while (parser.nextToken() != end) {
        if (parser.currentToken() == JsonToken.FIELD_NAME) parser.nextToken()
        add(parser.currentStructure(factory))
      }
    }
  }
}

private fun JsonParser.currentStructure(factory: JsonFactory = codec.factory): String {
  val text = StringWriter()
  factory.createGenerator(text).use { it.copyCurrentStructureExact(this) }
  return text.toString()
}

// What surrounds the answers, named as in api.yaml.

internal class FlatPage<T> @JsonCreator constructor(
  @JsonProperty("items", required = true) val items: List<T>,
  @JsonProperty("totalCount", required = true) val totalCount: Long,
)

internal class PartitionedPage<T> @JsonCreator constructor(
  @JsonProperty("partitions", required = true) val partitions: List<FlatPage<T>>,
  @JsonProperty("totalCount", required = true) val totalCount: Long,
)

internal class DecisionAnswer @JsonCreator constructor(
  @JsonProperty("decisionInstanceKey", required = true) val decisionInstanceKey: Long,
  @JsonProperty("decisionOutput", required = true) val decisionOutput: RawJson,
  @JsonProperty("evaluatedDecisions", required = true) val evaluatedDecisions: List<EvaluatedDecisionAnswer>,
)

internal class EvaluatedDecisionAnswer @JsonCreator constructor(
  @JsonProperty("decisionId", required = true) val decisionId: String,
  @JsonProperty("decisionName", required = true) val decisionName: String,
  @JsonProperty("decisionType", required = true) val decisionType: DecisionType,
  @JsonProperty("dmnResourceDefinitionId", required = true) val dmnResourceDefinitionId: String,
  @JsonProperty("dmnResourceDefinitionKey", required = true) val dmnResourceDefinitionKey: Long,
  @JsonProperty("matchedRules", required = true) val matchedRules: List<MatchedRule>,
) {

  internal class MatchedRule @JsonCreator constructor(@JsonProperty("evaluatedOutputs", required = true) val evaluatedOutputs: List<Output>)

  internal class Output @JsonCreator constructor(@JsonProperty("outputName", required = true) val outputName: String)

  fun toEvaluatedDecision() = EvaluatedDecision(
    id = decisionId,
    name = decisionName,
    type = decisionType,
    resourceId = dmnResourceDefinitionId,
    resourceKey = dmnResourceDefinitionKey,
    // every rule has all outputs of the table
    outputNames = matchedRules.firstOrNull()?.evaluatedOutputs?.map { it.outputName },
  )
}

internal class ProcessDefinitionCreated @JsonCreator constructor(
  @JsonProperty("processDefinitionKey", required = true) val key: Long,
)

internal class DmnResourceDefinitionCreated @JsonCreator constructor(
  @JsonProperty("dmnResourceDefinitionKey", required = true) val key: Long,
)

internal class LockExtendedAnswer @JsonCreator constructor(
  @JsonProperty("lockUntil", required = true) val lockUntil: Instant,
)

internal class SystemStatus @JsonCreator constructor(
  @JsonProperty("git", required = true) val git: Git,
  @JsonProperty("build", required = true) val build: Build,
) {

  internal class Git @JsonCreator constructor(@JsonProperty("commitId", required = true) val commitId: String)

  internal class Build @JsonCreator constructor(@JsonProperty("version", required = true) val version: String)
}

internal class Health @JsonCreator constructor(@JsonProperty("reasons") val reasons: List<String>?)

/** The engine's error. A proxy may answer with anything, so nothing is required. */
internal class ErrorAnswer @JsonCreator constructor(
  @JsonProperty("code") val code: String?,
  @JsonProperty("message") val message: String?,
)
