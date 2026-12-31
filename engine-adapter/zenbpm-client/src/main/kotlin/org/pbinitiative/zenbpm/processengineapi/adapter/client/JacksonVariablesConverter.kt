/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamWriteConstraints
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import java.io.StringWriter

/**
 * Variables through Jackson 2. Without a mapper of the application's own, numbers come back as Jackson reads them: an `Int` where
 * it fits, else a `Long` or a `BigInteger`, and a `Double` for a fraction. Such a mapper also reads a text and a name of any length; one of the
 * application's own stops at the limit it has, which in Jackson is 20 million characters.
 */
class JacksonVariablesConverter(private val mapper: ObjectMapper = JsonMapper.builder(jsonForVariables()).build()) : VariablesConverter {

  // A root name would wrap every value, and is meant for documents of the application.
  private val writer = mapper.writer().without(SerializationFeature.WRAP_ROOT_VALUE)
  private val reader = mapper.readerForMapOf(Any::class.java).without(DeserializationFeature.UNWRAP_ROOT_VALUE)

  // The object is written here and only its values by the mapper: one that leaves out what is null would leave out the variable.
  override fun toJson(variables: Map<String, Any?>): String {
    val text = StringWriter()
    try {
      writer.createGenerator(text).use { json ->
        json.writeStartObject()
        variables.forEach { (name, value) ->
          json.writeFieldName(name)
          writer.writeValue(json, value)
        }
        json.writeEndObject()
      }
    } catch (e: JsonProcessingException) {
      throw IllegalArgumentException("The variables ${variables.keys} cannot be written as JSON.", e)
    }
    return text.toString()
  }

  override fun fromJson(json: String): Map<String, Any?> = try {
    reader.readValue<Map<String, Any?>?>(json) ?: emptyMap()
  } catch (e: JsonProcessingException) {
    // Neither Jackson's text nor its exception as the cause: both quote what the parser met, which is the application's data.
    throw IllegalArgumentException("The variables are no JSON object that can be read (${e.javaClass.simpleName}).")
  }

  override fun <T : Any> fromJson(json: String, type: Class<T>): T? = try {
    mapper.readerFor(type).without(DeserializationFeature.UNWRAP_ROOT_VALUE).readValue<T?>(json)
  } catch (e: JsonProcessingException) {
    // as above
    throw cannotBeRead(type, e)
  } catch (e: RuntimeException) {
    // A deserializer of the application's, whose text quotes the data as well. Jackson wraps what it throws for a property, and not for the value itself.
    throw cannotBeRead(type, e)
  }

  private fun cannotBeRead(type: Class<*>, reason: Exception) = IllegalArgumentException("It cannot be read as ${type.name} (${reason.javaClass.simpleName}).")
}

/** For an answer as a whole, in which variables are passed on as they are. Nothing bounds what an instance holds and a job carries, so no limit of Jackson's may make one unreadable. */
internal fun jsonOfAnySize(): JsonFactory = JsonFactory.builder()
  .streamReadConstraints(
    StreamReadConstraints.builder().maxStringLength(Int.MAX_VALUE).maxNameLength(Int.MAX_VALUE).maxNumberLength(Int.MAX_VALUE).maxNestingDepth(Int.MAX_VALUE).build()
  )
  .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(Int.MAX_VALUE).build())
  .build()

/** For variables that become objects. How deep they are nested stays bounded: whoever goes through them needs a piece of the stack for each level. */
private fun jsonForVariables(): JsonFactory = JsonFactory.builder()
  .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Int.MAX_VALUE).maxNameLength(Int.MAX_VALUE).build())
  .build()
