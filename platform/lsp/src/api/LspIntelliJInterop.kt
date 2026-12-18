// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.eclipse.lsp4j.CodeLens
import org.jetbrains.annotations.ApiStatus

/**
 * Additional functions of an [LspClient] that the LSP specification does not define.
 *
 * Only the IntelliJ Server integration needs these functions. The LSP client of the IDE implements this interface.
 * @see intelliJInterop
 */
@ApiStatus.Experimental
interface LspIntelliJInterop {
  /**
   * Returns the code lenses of [file] from the last `textDocument/codeLens` answer of the server.
   *
   * The function sends no request and does not wait. Use it where a request is too slow, for example in an action update.
   * The IDE asks the server for the code lenses of a file that is open in an editor.
   * The client descriptor must use [com.intellij.platform.lsp.api.customization.LspCodeLensSupport] for that file.
   * Otherwise, or before the first answer, the list is empty.
   * When the document changed after the last answer, the function can schedule a new request.
   */
  @RequiresReadLock
  fun getCachedCodeLenses(file: VirtualFile): List<LspCachedCodeLens>

  companion object {
    /**
     * Get LspIntelliJInterop instance from LspClient
     */
    fun LspClient.intelliJInterop(): LspIntelliJInterop = this as LspIntelliJInterop
  }
}

/**
 * One code lens from the last `textDocument/codeLens` answer of the server, see [LspIntelliJInterop.getCachedCodeLenses].
 *
 * [textRange] is the range of the lens in the current document of the file. The range follows the edits made after the answer.
 * The range in [codeLens] is the range from the server answer, so it can be out of date.
 */
@ApiStatus.Experimental
class LspCachedCodeLens(val textRange: TextRange, val codeLens: CodeLens) {
  override fun toString(): String = "LspCachedCodeLens($textRange, ${codeLens.command?.command})"
}
