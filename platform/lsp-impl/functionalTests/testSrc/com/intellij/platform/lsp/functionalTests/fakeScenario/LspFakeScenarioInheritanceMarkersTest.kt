// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.functionalTests.fakeScenario

import com.intellij.platform.lsp.functionalTests.fakeServer.FakeLspIntegration
import com.intellij.platform.lsp.functionalTests.fakeServer.SLOW_SERVER_START
import com.intellij.platform.lsp.functionalTests.util.ClientCustomization
import com.intellij.platform.lsp.functionalTests.util.SharedLspIde
import com.intellij.platform.lsp.functionalTests.util.gutterTooltips
import com.intellij.platform.lsp.functionalTests.util.waitForValue
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Cases of `LspInheritanceMarkersTest` of `intellij.platform.lsp.impl.tests` that need the daemon of a running IDE,
 * which runs the line marker pass on its own: the test never runs a highlighting pass.
 */
@ExtendWith(SharedLspIde::class)
internal class LspFakeScenarioInheritanceMarkersTest {
  @Test
  fun `markers show without an edit when the file opens before the server runs`(fakeLsp: FakeLspIntegration) = fakeLsp.scenario(
    INHERITANCE, clientCustomization = ClientCustomization.INHERITANCE_MARKERS, initializeDelay = SLOW_SERVER_START,
  ) {
    val serverSession = unstartedServerSession()
    val file = addFile("test.txt", "interface I { fun m() }")
    // The server starts when the file opens, so the URI is known only in the handlers.
    val fileUri by lazy { serverSession.fileUri(file) }

    serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri.endsWith("/$file") }) {
      val member = DocumentSymbol("m", SymbolKind.Method, range(0, 18, 0, 19), range(0, 18, 0, 19))
      listOf(Either.forRight(DocumentSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), range(0, 10, 0, 11)).apply {
        children = listOf(member)
      }))
    }
    serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
      Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
    }
    serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
      listOf(TypeHierarchyItem("I", SymbolKind.Interface, fileUri, range(0, 10, 0, 11), range(0, 10, 0, 11)))
    }
    serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) {
      listOf(TypeHierarchyItem("Impl", SymbolKind.Interface, fileUri, range(0, 14, 0, 15), range(0, 14, 0, 15)))
    }
    serverSession.openFile(file)

    waitForValue("The gutter shows the markers of the interface and of its member",
                 getter = { frame.gutterTooltips() }, checker = { it == listOf("Has implementations", "Has implementations") })
  }
}

private val INHERITANCE: ServerCapabilities.() -> Unit = {
  documentSymbolProvider = Either.forLeft(true)
  implementationProvider = Either.forLeft(true)
  typeHierarchyProvider = Either.forLeft(true)
}

private fun range(startLine: Int, startCharacter: Int, endLine: Int, endCharacter: Int): Range =
  Range(Position(startLine, startCharacter), Position(endLine, endCharacter))
