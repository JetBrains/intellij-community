// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl

import com.intellij.gradle.xdl.lsp.XdlLspClientDescriptor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.util.applySimpleTextEdits
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ResourceOperation
import org.eclipse.lsp4j.SnippetTextEdit
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

/**
 * Emulate the XDL server behavior of show effective settings.
 *
 * Sends the `workspace/applyEdit` request of `xdl.showEffectiveDefinition` through the client of
 * [XdlLspClientDescriptor], then applies the edit that reaches the platform handler to the documents. The application
 * step follows the order of `LspIntentionAction.applyWorkspaceEdit` and uses the same platform function.
 */
@TestApplication
class XdlEndOfDocumentMarkerTest {
  private val rootFixture = tempPathFixture()
  private val project by projectFixture(rootFixture)
  private val root: Path by rootFixture

  @Test
  fun `the marker fills a created file`() {
    val descriptor = XdlLspClientDescriptor(project, file(root), Path.of("xdl-lsp"))
    val created = descriptor.getFileUri(file(root)) + "/settings.effective.xdl"
    val fill = TextEdit(Range(Position(0, 0), Position(Int.MAX_VALUE, 0)), "settings {}\n")
    val edit = WorkspaceEdit(listOf(Either.forRight(CreateFile(created)), textDocumentEdit(created, fill)))

    applyToDocuments(descriptor, sendThroughTheClient(descriptor, edit))

    val document = FileDocumentManager.getInstance().getDocument(descriptor.findFileByUri(created)!!)!!
    assertThat(document.text).isEqualTo("settings {}\n")
  }

  private fun sendThroughTheClient(descriptor: XdlLspClientDescriptor, edit: WorkspaceEdit): WorkspaceEdit {
    var received: WorkspaceEdit? = null
    val handler = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LspServerNotificationsHandler::class.java)) { _, method, args ->
      check(method.name == "applyEdit") { "Unexpected call: ${method.name}" }
      received = (args[0] as ApplyWorkspaceEditParams).edit
      CompletableFuture.completedFuture(ApplyWorkspaceEditResponse(true))
    } as LspServerNotificationsHandler

    descriptor.createLsp4jClient(handler).applyEdit(ApplyWorkspaceEditParams(edit)).get()

    return received ?: error("The edit did not reach the platform handler")
  }

  private fun applyToDocuments(descriptor: XdlLspClientDescriptor, edit: WorkspaceEdit) = runInEdtAndWait {
    WriteCommandAction.runWriteCommandAction(project) {
      for (change in edit.documentChanges.orEmpty()) {
        when (val operation = change.get()) {
          is CreateFile -> file(root).createChildData(this, operation.uri.substringAfterLast('/'))
          is TextDocumentEdit -> {
            val file = descriptor.findFileByUri(operation.textDocument.uri)!!
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            assertThat(applySimpleTextEdits(document, operation.edits)).describedAs("The platform applies the edit").isTrue()
          }
        }
      }
    }
  }

  private fun file(path: Path): VirtualFile =
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) ?: error("Not in the VFS: $path")

  private fun textDocumentEdit(uri: String, textEdit: TextEdit): Either<TextDocumentEdit, ResourceOperation> {
    val edits = listOf(Either.forLeft<TextEdit, SnippetTextEdit>(textEdit))
    return Either.forLeft(TextDocumentEdit(VersionedTextDocumentIdentifier(uri, null), edits))
  }
}
