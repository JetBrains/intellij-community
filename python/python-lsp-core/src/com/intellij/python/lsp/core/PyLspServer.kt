// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.lsp.core

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.lsp.api.Lsp4jServer
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import java.util.concurrent.CompletableFuture

interface PyLspServer : Lsp4jServer {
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
}
