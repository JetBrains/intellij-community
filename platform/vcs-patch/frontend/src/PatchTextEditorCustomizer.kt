// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.withLogging
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorCustomizer
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchHunkBackground
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val LOG = logger<PatchTextEditorCustomizer>()

/**
 * Hides the caret row background in the editor of a patch file, and paints the hunks as rounded blocks with [PatchHunkBackground].
 * Shows the counts of each collapsed hunk and section with [PatchFoldSummaryInlays], and a line between two files with
 * [PatchFileSeparators].
 *
 * The background of the caret row hides the background of an added or a removed hunk line.
 */
internal class PatchTextEditorCustomizer : TextEditorCustomizer {
  override fun customize(textEditor: TextEditor, coroutineScope: CoroutineScope) {
    if (!PatchFile.hasPatchLanguage(textEditor.file)) return
    coroutineScope.launch(Dispatchers.EDT) {
      val editor = textEditor.editor
      editor.settings.isCaretRowShown = false
      if (editor is EditorEx) {
        LOG.withLogging { PatchHunkBackground.install(editor) }
        LOG.withLogging { PatchFoldSummaryInlays.install(editor, coroutineScope) }
        LOG.withLogging { PatchFileSeparators.install(editor, coroutineScope) }
      }
    }
  }
}
