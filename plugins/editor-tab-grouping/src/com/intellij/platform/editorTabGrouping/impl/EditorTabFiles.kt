// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

internal data class TabFile(
  val file: VirtualFile,
  /** The project that owns the editor. It does not tell which project the file belongs to. */
  val project: Project,
  val isAgent: Boolean = isAirEditorTabClass(file.javaClass.name),
  /** Identifies the tab. Two tabs can show one file of one project. */
  val key: Any = file,
  /** What the tab shows, or `null` when [file] tells it. */
  val source: TabSource? = null,
)

internal fun EditorTabKey.tabFile(): TabFile? {
  val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { it.uiDataSnapshot(this) }
  return TabFile(file, context.getData(CommonDataKeys.PROJECT) ?: return null, key = this)
}
