// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.hyperlinks

// @spec community/plugins/terminal/openspec/specs/hyperlinks/spec.md

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.ExtensionPointName
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.hyperlinks.TerminalHyperlinkId
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksSessionId

/**
 * Opens a clicked file hyperlink of a terminal editor in place of the terminal.
 *
 * The terminal opens the file of a hyperlink in the project of the terminal. A plugin that shows a terminal in the
 * frame of another project registers a handler to open the file elsewhere. The terminal asks the handlers on a click
 * on a hyperlink that a filter found and that names a file, before it sends the click to the backend. A click on an
 * OSC 8 hyperlink asks no handler.
 */
@ApiStatus.Internal
interface TerminalFileHyperlinkClickHandler {
  /**
   * Opens the file hyperlink [hyperlinkId] of the hyperlinks session [sessionId] that [editor] shows.
   *
   * Returns `true` when the handler opened the file. On `false` the terminal asks the next handler. When no handler
   * opened the file, the terminal opens it in the project of the terminal.
   */
  suspend fun openFileHyperlink(editor: Editor, sessionId: TerminalHyperlinksSessionId, hyperlinkId: TerminalHyperlinkId): Boolean

  companion object {
    val EP_NAME: ExtensionPointName<TerminalFileHyperlinkClickHandler> =
      ExtensionPointName("org.jetbrains.plugins.terminal.fileHyperlinkClickHandler")
  }
}
