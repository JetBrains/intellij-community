// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.FileEntry
import org.jetbrains.annotations.ApiStatus

/**
 * The change of one tab of a window for [FileEditorManagerImpl.prepareTabs]. The list of the changes gives the order of the
 * tabs after [WorkspaceFileEditorManager.showTabs]. Each tab of the window needs one change.
 */
@ApiStatus.Internal
sealed interface WindowTabChange {
  /** The composite of the tab in the window now. */
  val composite: EditorComposite

  /** The tab of [composite] stays as the same tab. The `currentInTab` value of [fileEntry] selects it. */
  class Keep(override val composite: EditorComposite, val fileEntry: FileEntry) : WindowTabChange

  /**
   * A new composite of [file] replaces the tab of [composite]. [fileEntry] gives the pin, the preview, the selection and
   * the saved editor state of the new composite, and [hint] goes to the composite creation. With no new composite, the
   * tab of [composite] stays.
   */
  class Replace(
    override val composite: EditorComposite,
    val file: VirtualFile,
    val fileEntry: FileEntry,
    val hint: FileEditorOpenOptionsHint?,
  ) : WindowTabChange

  /** The tab of [composite] closes. */
  class Close(override val composite: EditorComposite) : WindowTabChange
}
