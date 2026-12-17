// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api

import com.intellij.openapi.util.TextRange
import org.eclipse.lsp4j.CodeLens
import org.jetbrains.annotations.ApiStatus

/**
 * One code lens from the last `textDocument/codeLens` answer of the server, see [LspClient.getCachedCodeLenses].
 *
 * [textRange] is the range of the lens in the current document of the file. The range follows the edits made after the answer.
 * The range in [codeLens] is the range from the server answer, so it can be out of date.
 */
@ApiStatus.Experimental
class LspCachedCodeLens(val textRange: TextRange, val codeLens: CodeLens) {
  override fun toString(): String = "LspCachedCodeLens($textRange, ${codeLens.command?.command})"
}
