// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.intellij.gradle.xdl.lsp.XdlInitializationOptions
import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The server reads `initializationOptions` once, at initialize, and silently ignores keys it does not know.
 * A typo therefore produces no error — the feature just never appears. These tests pin the wire shape against
 * the documented option names so a rename cannot fail silently.
 */
@TestApplication
class XdlInitializationOptionsTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  private val gson = Gson()

  @BeforeEach
  fun setUp() {
    // The light project is shared across test methods, so settings must start from defaults.
    XdlSettings.getInstance(project).resetForTests()
  }

  private fun serialize(): JsonObject {
    val options = XdlInitializationOptions.from(XdlSettings.getInstance(project))
    return gson.toJsonTree(options).asJsonObject
  }

  @Test
  fun `test option names match the server contract`() {
    val json = serialize()

    assertTrue(json.has("semanticTokens"))
    assertTrue(json.has("eagerDiagnostics"))
    assertTrue(json.has("suppressReadOnlySchemaDiagnostics"))
    assertTrue(json.has("inlayHints"))
    assertTrue(json.has("provenance"))

    val hints = json.getAsJsonObject("inlayHints")
    assertTrue(hints.has("defaults"))
    assertTrue(hints.has("refinements"))
    assertTrue(hints.has("branches"))
    assertTrue(hints.has("extensions"))
    assertTrue(hints.has("composition"))
    assertTrue(hints.has("preserveLocations"))
    assertTrue(hints.has("tooltipFormat"))

    val provenance = json.getAsJsonObject("provenance")
    assertTrue(provenance.has("codeLens"))
    assertTrue(provenance.has("documentLens"))
  }

  @Test
  fun `test defaults enable server-driven highlighting`() {
    // The plugin ships no lexer, so semantic tokens are the only source of highlighting.
    assertTrue(serialize().get("semanticTokens").asBoolean)
  }

  @Test
  fun `test hint tooltips request markdown`() {
    // The toolkit pins plaintext for LSP4IJ, which renders MarkupContent on hint label parts as empty tooltips.
    // The platform LSP client renders markdown, so the richer format is correct here.
    val hints = serialize().getAsJsonObject("inlayHints")
    assertEquals("markdown", hints.get("tooltipFormat").asString)
  }

  @Test
  fun `test hint label locations are preserved for click-to-navigate`() {
    // The toolkit tells LSP4IJ users to disable this because that client ignores `location` on label parts.
    val hints = serialize().getAsJsonObject("inlayHints")
    assertTrue(hints.get("preserveLocations").asBoolean)
  }

  @Test
  fun `test read-only schema diagnostics are muted`() {
    // Bootstrap and library schemas are not the user's to fix.
    assertTrue(serialize().get("suppressReadOnlySchemaDiagnostics").asBoolean)
  }

  @Test
  fun `test the document lens is off because actions replace it`() {
    // The pinned lens exists as an IntelliJ workaround for clients that cannot invoke server commands.
    // This plugin registers Show Effective Definition as a real action, so the lens would be redundant.
    assertFalse(serialize().getAsJsonObject("provenance").get("documentLens").asBoolean)
  }

  @Test
  fun `test settings changes are reflected in the wire shape`() {
    val settings = XdlSettings.getInstance(project)
    settings.hintComposition = true
    settings.eagerDiagnostics = true
    settings.provenanceDocumentLens = true

    val json = serialize()

    assertTrue(json.getAsJsonObject("inlayHints").get("composition").asBoolean)
    assertTrue(json.get("eagerDiagnostics").asBoolean)
    assertTrue(json.getAsJsonObject("provenance").get("documentLens").asBoolean)
  }
}
