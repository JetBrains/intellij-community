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
  val project: Project,
  val isAgent: Boolean = isAirEditorTabClass(file.javaClass.name),
  val groupingProject: Project = project,
)

internal fun EditorTabKey.tabFile(): TabFile? {
  val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { it.uiDataSnapshot(this) }
  return TabFile(file, context.getData(CommonDataKeys.PROJECT) ?: return null)
}
