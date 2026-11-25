// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.ide.actions.ShowFilePathAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint

/** The key of the tab of a composite in a window. */
internal class EditorTabKeyImpl(
  @JvmField internal val window: EditorWindow,
  @JvmField internal val composite: EditorComposite,
) : EditorTabKey {
  override val file: VirtualFile
    get() = composite.file

  override val isPinned: Boolean
    get() = composite.isPinned

  override val isPreview: Boolean
    get() = composite.isPreview

  override fun close() {
    window.closeTabs(listOf(composite), EditorClosePurpose.USER)
  }

  override fun showFinder(point: RelativePoint) {
    ShowFilePathAction.show(composite.file, point)
  }

  override fun select(requestFocus: Boolean) {
    window.setSelectedComposite(composite, requestFocus)
  }

  override fun setPinned(pinned: Boolean) {
    window.setFilePinned(composite.file, pinned)
  }

  override fun uiDataSnapshot(sink: DataSink) {
    sink[CommonDataKeys.VIRTUAL_FILE] = composite.file
    sink[CommonDataKeys.VIRTUAL_FILE_ARRAY] = arrayOf(composite.file)
    sink[CommonDataKeys.PROJECT] = composite.project
  }
}
