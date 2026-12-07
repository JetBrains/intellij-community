// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.functionalTests.fakeScenario

import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.platform.lsp.functionalTests.fakeServer.FakeLspIntegration
import com.intellij.platform.lsp.functionalTests.fakeServer.FakeLspScenario
import com.intellij.platform.lsp.functionalTests.fakeServer.SLOW_SERVER_START
import com.intellij.platform.lsp.functionalTests.util.ClientCustomization
import com.intellij.platform.lsp.functionalTests.util.SharedLspIde
import com.intellij.platform.lsp.functionalTests.util.gutterTooltips
import com.intellij.platform.lsp.functionalTests.util.waitForValue
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensOptions
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ServerCapabilities
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Cases of `LspCodeLensTest` of `intellij.platform.lsp.impl.tests` that need the daemon of a running IDE,
 * which runs the line marker pass on its own: the test never runs a highlighting pass.
 *
 * Code Vision asks for the lenses too, and how often depends on the timing, so the tests allow more `textDocument/codeLens` requests
 * and check what the gutter shows.
 */
@ExtendWith(SharedLspIde::class)
internal class LspFakeScenarioCodeLensTest {
  @Test
  fun `gutter lenses show without an edit when the file opens before the server runs`(fakeLsp: FakeLspIntegration) = fakeLsp.scenario(
    CODE_LENSES, clientCustomization = ClientCustomization.GUTTER_CODE_LENSES, allowUnmatched = { DOCUMENT_SYNC + CODE_LENS },
    initializeDelay = SLOW_SERVER_START,
  ) {
    checkGutterLensOfNewFile()
  }

  @Test
  fun `gutter lenses show without an edit when the file opens before the server runs, with Code Vision off`(fakeLsp: FakeLspIntegration) = fakeLsp.scenario(
    CODE_LENSES, clientCustomization = ClientCustomization.GUTTER_CODE_LENSES, allowUnmatched = { DOCUMENT_SYNC + CODE_LENS },
    initializeDelay = SLOW_SERVER_START,
  ) {
    withCodeVisionDisabled {
      checkGutterLensOfNewFile()
    }
  }
}

private fun FakeLspScenario.checkGutterLensOfNewFile() {
  val serverSession = unstartedServerSession()
  val file = addFile("test.txt", "hello world")

  serverSession.expectRequest(serverSession.CODE_LENS, { it.textDocument.uri.endsWith("/$file") }) {
    listOf(CodeLens(Range(Position(0, 0), Position(0, 5)), Command("Run", ClientCustomization.GUTTER_LENS_COMMAND), null))
  }
  serverSession.openFile(file)

  // The tooltip of a gutter lens is its title.
  waitForValue("The gutter shows the code lens", getter = { frame.gutterTooltips() }, checker = { it == listOf("Run") })
}

/** Runs [block] with Code Vision off in the settings, which also stops Code Vision from asking for the lenses. */
private fun FakeLspScenario.withCodeVisionDisabled(block: () -> Unit) {
  val settings = driver.service(CodeVisionSettingsRef::class)
  driver.withContext(OnDispatcher.EDT) { settings.setCodeVisionEnabled(false) }
  try {
    block()
  }
  finally {
    driver.withContext(OnDispatcher.EDT) { settings.setCodeVisionEnabled(true) }
  }
}

private val CODE_LENSES: ServerCapabilities.() -> Unit = { codeLensProvider = CodeLensOptions(false) }

@Remote("com.intellij.codeInsight.codeVision.settings.CodeVisionSettings")
private interface CodeVisionSettingsRef {
  fun setCodeVisionEnabled(enabled: Boolean)
}
