// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint

/** A key of a tab with no window. It gives only [file], also as `VIRTUAL_FILE`. */
internal class TestEditorTabKey(override val project: Project, override val file: VirtualFile) : EditorTabKey {
  override val isPinned: Boolean get() = false
  override val isPreview: Boolean get() = false

  override fun close(): Unit = throw UnsupportedOperationException()

  override fun showFinder(point: RelativePoint): Unit = throw UnsupportedOperationException()

  override fun select(requestFocus: Boolean): Unit = throw UnsupportedOperationException()

  override fun setPinned(pinned: Boolean): Unit = throw UnsupportedOperationException()

  override fun uiDataSnapshot(sink: DataSink) {
    sink[CommonDataKeys.VIRTUAL_FILE] = file
  }
}
