// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.functionalTests.fakeScenario

import com.intellij.platform.lsp.functionalTests.fakeServer.FakeLspIntegration
import com.intellij.platform.lsp.functionalTests.fakeServer.SLOW_SERVER_START
import com.intellij.platform.lsp.functionalTests.util.SharedLspIde
import com.intellij.platform.lsp.functionalTests.util.inlineInlays
import com.intellij.platform.lsp.functionalTests.util.waitForValue
import org.eclipse.lsp4j.Color
import org.eclipse.lsp4j.ColorInformation
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Cases of `LspDocumentColorTest` of `intellij.platform.lsp.impl.tests` that need the daemon of a running IDE,
 * which runs the inlay pass on its own: the test never runs a highlighting pass.
 */
@ExtendWith(SharedLspIde::class)
internal class LspFakeScenarioDocumentColorTest {
  @Test
  fun `color swatches show without an edit when the file opens before the server runs`(fakeLsp: FakeLspIntegration) = fakeLsp.scenario(
    COLORS, initializeDelay = SLOW_SERVER_START,
  ) {
    val serverSession = unstartedServerSession()
    val file = addFile("test.txt", "color: red")

    serverSession.expectRequest(serverSession.DOCUMENT_COLOR, { it.textDocument.uri.endsWith("/$file") }) {
      listOf(ColorInformation(Range(Position(0, 7), Position(0, 10)), Color(1.0, 0.0, 0.0, 1.0)))
    }
    val editor = serverSession.openFile(file)

    // The renderer of a swatch prints `<image>`.
    waitForValue("The editor shows the color swatch", getter = { editor.inlineInlays() }, checker = { it == listOf(7 to "<image>") })
  }
}

private val COLORS: ServerCapabilities.() -> Unit = { colorProvider = Either.forLeft(true) }
