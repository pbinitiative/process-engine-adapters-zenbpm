/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.SerializationFeature
import java.io.StringWriter

/**
 * Variables through a mapper of Jackson 3, which Spring Boot 4 gives an application. The counterpart of `JacksonVariablesConverter` in the client, which is for
 * Jackson 2, see decision 31 in the repository's DECISIONS.md. The mapper decides how a value looks; that every variable is sent, also one that is `null`, it does
 * not.
 */
class Jackson3VariablesConverter(private val mapper: ObjectMapper) : VariablesConverter {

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
          json.writeName(name)
          writer.writeValue(json, value)
        }
        json.writeEndObject()
      }
    } catch (e: JacksonException) {
      throw IllegalArgumentException("The variables ${variables.keys} cannot be written as JSON.", e)
    }
    return text.toString()
  }

  override fun fromJson(json: String): Map<String, Any?> = try {
    reader.readValue<Map<String, Any?>?>(json) ?: emptyMap()
  } catch (e: JacksonException) {
    // Neither Jackson's text nor its exception as the cause: both quote what the parser met, which is the application's data.
    throw IllegalArgumentException("The variables are no JSON object that can be read (${e.javaClass.simpleName}).")
  }

  override fun <T : Any> fromJson(json: String, type: Class<T>): T? = try {
    mapper.readerFor(type).without(DeserializationFeature.UNWRAP_ROOT_VALUE).readValue<T?>(json)
  } catch (e: RuntimeException) {
    // As above. Not only an exception of Jackson: it does not wrap what a deserializer of the application throws for the value itself, whose text quotes the data as well.
    throw IllegalArgumentException("It cannot be read as ${type.name} (${e.javaClass.simpleName}).")
  }
}
