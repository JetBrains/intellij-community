// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.components.service
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.isFile
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.recentFiles.frontend.model.FrontendRecentFilesModel

internal class RecentFilesEditorTypingListener(private val workspace: Workspace) : AnActionListener {
  private val interval = Registry.intValue("switcher.typing.debounce.interval.ms", 3000)

  override fun afterEditorTyping(c: Char, dataContext: DataContext) {
    if (dataContext.getData(CommonDataKeys.WORKSPACE) !== workspace) return
    val project = dataContext.getData(CommonDataKeys.PROJECT) ?: return
    if (project.workspace !== workspace) return
    val file = dataContext.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf { it.isFile } ?: return
    workspace.service<FrontendRecentFilesModel>().fileTyped(project, file, interval)
  }
}
