// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.lsp.core

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.Lsp4jServer
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import java.util.concurrent.CompletableFuture

interface PyLspServer : Lsp4jServer {
  companion object {
    /** Pyrefly sends the hover in this kind when the client lists it in `hover.contentFormat`. */
    const val JSON_MARKUP_KIND: String = "json"
  }

  /**
   * The innermost expression comes first. With [ExpressionTypeParams.range], the answer has only the expressions that contain
   * the range, or only one expression when the range is the range of that expression.
   */
  @JsonRequest("intellij/expressionType")
  fun expressionType(params: ExpressionTypeParams): CompletableFuture<List<ExpressionTypeInfo>?>

  data class ExpressionTypeParams(val textDocument: TextDocumentIdentifier, val position: Position, val range: Range?)

  data class ExpressionTypeInfo(val range: Range, val hint: @NlsSafe String, val hasAdvanced: Boolean)

  /** The answer is null when no declaration at the position has a qualified name. */
  @JsonRequest("intellij/qualifiedName")
  fun qualifiedName(params: TextDocumentPositionParams): CompletableFuture<String?>

  /** The answer has one group for each supertype that declares members. */
  @JsonRequest("intellij/inheritedMembers")
  fun inheritedMembers(params: TextDocumentPositionParams): CompletableFuture<List<InheritedMembersGroup>?>

  data class InheritedMembersGroup(val supertype: TypeHierarchyItem, val members: List<DocumentSymbol>)

  /**
   * The answer has one entry for each position, in the same order. A position must be on the name of a declaration. When
   * [SuperDeclarationsParams.enclosing] is true, it can also be in the body of the declaration, as for Go to Super.
   */
  @JsonRequest("intellij/superDeclarations")
  fun superDeclarations(params: SuperDeclarationsParams): CompletableFuture<List<SuperDeclarationsEntry>?>

  data class SuperDeclarationsParams(val textDocument: TextDocumentIdentifier, val positions: List<Position>, val enclosing: Boolean)

  data class SuperDeclarationsEntry(val targets: List<SuperDeclarationTarget>)

  data class SuperDeclarationTarget(val location: Location)

  /**
   * The answer has one entry for each range, in the same order. For a class, the implementations are its subclasses. This is a
   * request of Pyrefly, not of the IntelliJ language server. [PyLspServerCallbacks] receives its refresh notification.
   */
  @JsonRequest("pyrefly/textDocument/overrideCodeLens")
  fun overrideCodeLens(params: OverrideCodeLensParams): CompletableFuture<List<OverrideCodeLensTargets>?>

  data class OverrideCodeLensParams(
    val textDocument: VersionedTextDocumentIdentifier,
    val ranges: List<Range>,
    val refreshSupport: Boolean,
  )

  data class OverrideCodeLensTargets(val parents: List<OverrideCodeLensTarget>, val implementations: List<OverrideCodeLensTarget>)

  data class OverrideCodeLensTarget(val uri: String, val range: Range, val name: @NlsSafe String)
}

/** Receives the messages of a Python language server that are not standard LSP. The server sends these messages to the IDE. */
class PyLspServerCallbacks(handler: LspServerNotificationsHandler, private val project: Project) : Lsp4jClient(handler) {
  @JsonNotification("pyrefly/overrideCodeLens/refresh")
  fun overrideCodeLensRefresh(@Suppress("unused") params: Any?) {
    if (project.isDisposed) return
    project.service<PyLspOverrideCodeLensTracker>().incModificationCount()
    DaemonCodeAnalyzer.getInstance(project).restart("The language server refreshed the override code lens")
  }

  /**
   * The server does not send this request. This declaration sets the result type of `textDocument/references` to
   * [ReferenceLocation], so that lsp4j keeps the reference kinds. The platform reads the client declarations after the server
   * declarations. Thus, this declaration replaces the standard declaration. The server interface cannot declare the request
   * again, because lsp4j does not accept two declarations of one request in one interface.
   */
  @JsonRequest("textDocument/references")
  fun referencesWithKinds(@Suppress("unused") params: ReferenceParams): CompletableFuture<List<ReferenceLocation>> =
    CompletableFuture.failedFuture(UnsupportedOperationException("The IDE does not answer textDocument/references"))

  /**
   * A location of `textDocument/references` with the kind of the reference. The server adds the kind when the initialization
   * options contain `referenceKinds`.
   */
  class ReferenceLocation : Location() {
    /** The value is null when the server does not know the access. */
    var access: Access? = null

    var isImport: Boolean = false
  }

  /** lsp4j reads an enum constant by its name. Thus, the names are the same as the values that the server sends. */
  @Suppress("EnumEntryName")
  enum class Access { read, write, readWrite }
}

/** A cached answer of [PyLspServer.overrideCodeLens] is valid only for one count of refresh notifications. */
@Service(Service.Level.PROJECT)
class PyLspOverrideCodeLensTracker : SimpleModificationTracker()
