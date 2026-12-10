// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.settings

import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The store persists [XdlSettingsState] through the XML serializer, which binds only mutable properties.
 * An unbound property is not an error anywhere — the value just resets on project reopen. This test flips
 * every default, so a property the serializer cannot bind fails the round trip.
 */
class XdlSettingsStateTest {
  @Test
  fun `every non-default value survives an XML round trip`() {
    val state = XdlSettingsState(
      toolkitHome = "/opt/xdl-toolkit",
      semanticTokens = false,
      eagerDiagnostics = true,
      hintDefaults = false,
      hintRefinements = false,
      hintBranches = false,
      hintExtensions = false,
      hintComposition = true,
      provenanceCodeLens = false,
      provenanceDocumentLens = true,
      syncOnGradleImport = false,
      autoSyncOnStale = false,
    )

    val element = XmlSerializer.serialize(state)
    val restored = XmlSerializer.deserialize(element, XdlSettingsState::class.java)

    assertEquals(state, restored)
  }
}
