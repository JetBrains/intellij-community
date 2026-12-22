// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.diff.editor.DiffViewerVirtualFile
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.nio.file.Path

/** What a tab shows, for a tab whose own file does not tell it. */
internal sealed interface TabSource {
  /** The tab still loads what it shows, and another source follows. */
  data object Loading : TabSource

  /** Nothing tells what the tab shows. */
  data object Unavailable : TabSource

  data class Known(
    /** The files that the tab shows. A side with no local file, such as the text of the clipboard, adds nothing. */
    val files: Set<VirtualFile> = emptySet(),
    /** The local paths that the tab shows with no file for them, because a file of a change can be gone. */
    val paths: Set<Path> = emptySet(),
    /** The exact folder of the project that the tab works in. */
    val scope: Path? = null,
  ) : TabSource
}

/**
 * The source of the tab of [file] now and after each change, or `null` when the file itself tells what the tab shows.
 * It loads nothing. [editors] gives the editors of the tab, or `null` until they exist.
 */
internal fun tabSources(file: VirtualFile, editors: () -> Flow<List<FileEditor>?>): Flow<TabSource>? = when {
  file is DiffViewerVirtualFile -> diffTabSources(editors())
  file.javaClass.name == AIR_SESSION_FILE -> airTabSources(file)
  else -> null
}

/** The editors of [tab] in this window, or `null` until they exist. It does not start an editor. */
internal fun EditorWindow.editorsOf(tab: TabFile): Flow<List<FileEditor>?> {
  val composite = getComposite(tab.project, tab.file) ?: return flowOf(emptyList())
  // The composite selects an editor each time it gets its editors.
  return composite.selectedEditorWithProvider.map { if (composite.isAvailable()) composite.allEditors else null }
}
