// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.functionalTests.fakeScenario

import com.intellij.platform.lsp.functionalTests.fakeServer.FakeLspIntegration
import com.intellij.platform.lsp.functionalTests.fakeServer.SLOW_SERVER_START
import com.intellij.platform.lsp.functionalTests.util.SharedLspIde
import com.intellij.platform.lsp.functionalTests.util.inlineInlays
import com.intellij.platform.lsp.functionalTests.util.waitForValue
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Cases of `LspInlayHintTest` of `intellij.platform.lsp.impl.tests` that need the daemon of a running IDE,
 * which runs the inlay pass on its own: the test never runs a highlighting pass.
 */
@ExtendWith(SharedLspIde::class)
internal class LspFakeScenarioInlayHintTest {
  @Test
  fun `hints show without an edit when the file opens before the server runs`(fakeLsp: FakeLspIntegration) = fakeLsp.scenario(
    INLAY_HINTS, initializeDelay = SLOW_SERVER_START,
  ) {
    val serverSession = unstartedServerSession()
    val file = addFile("test.txt", "hello world")

    serverSession.expectRequest(serverSession.INLAY_HINT, { it.textDocument.uri.endsWith("/$file") }) {
      listOf(InlayHint(Position(0, 5), Either.forLeft(": String")))
    }
    val editor = serverSession.openFile(file)

    waitForValue("The editor shows the inlay hint", getter = { editor.inlineInlays() }, checker = { it == listOf(5 to ": String") })
  }
}

private val INLAY_HINTS: ServerCapabilities.() -> Unit = { inlayHintProvider = Either.forLeft(true) }
