/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, adapted there from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import java.util.Properties

/**
 * The engine this build is tested against, see decision 6 in the repository's DECISIONS.md. Maven writes both values of the
 * root POM into a resource of this module, so `-Dzenbpm.image=` and `-Dzenbpm.commit=` on Maven's command line change them.
 */
internal object EnginePin {

  private const val RESOURCE = "engine.properties"

  // A name with a tag, or a name with a digest. Testcontainers refuses a name with both.
  private val imageForm = Regex("""(?:[^\s@/]+/)*[^\s@/:]+(?::\w[\w.-]{0,127}|@sha256:[0-9a-f]{64})""")
  private val commitForm = Regex("[0-9a-f]{40}")

  private val properties: Properties by lazy {
    Properties().apply {
      checkNotNull(EnginePin::class.java.getResourceAsStream(RESOURCE)) {
        "'$RESOURCE' is missing beside ${EnginePin::class.java.name}. Maven writes it; build the module 'zenbpm-test-container' with Maven once."
      }.use { load(it) }
    }
  }

  val image: String by lazy { checkedImage(properties.getProperty("zenbpm.image")) }

  val commit: String by lazy { checkedCommit(properties.getProperty("zenbpm.commit")) }

  fun checkedImage(value: String?): String =
    checked("zenbpm.image", value, imageForm, "an image with a tag, 'name:tag', or with a digest, 'name@sha256:<64 hexadecimal characters>'")

  /** The full commit only: a shortened one can stand for more than one commit as the engine's history grows. */
  fun checkedCommit(value: String?): String =
    checked("zenbpm.commit", value, commitForm, "a full commit, 40 hexadecimal characters in lower case")

  private fun checked(property: String, value: String?, form: Regex, description: String): String {
    check(!value.isNullOrBlank() && !value.contains("\${")) {
      "'$property' is '$value' in '$RESOURCE', so Maven has not filled it in. Check the property in the root POM."
    }
    check(form.matches(value)) { "'$property' is '$value', but has to be $description. Correct it in the root POM or on the command line." }
    return value
  }
}
