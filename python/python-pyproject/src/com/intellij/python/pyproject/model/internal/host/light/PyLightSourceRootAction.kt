// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.python.pyproject.model.internal.PyProjectScopeService
import com.intellij.python.pyproject.model.internal.PyProjectTomlBundle
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyErrorDetail
import kotlinx.coroutines.launch
import java.nio.file.Path

internal class PyLightSourceRootAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val marked = selection(e)?.let { (host, path) -> host.sourceRootMark(path) }
    e.presentation.isEnabledAndVisible = marked != null
    if (marked != null) {
      e.presentation.text = if (marked) PyProjectTomlBundle.message("light.host.unmark.source.root") else templateText
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val (host, path) = selection(e) ?: return
    val marked = host.sourceRootMark(path) ?: return
    project.service<PyProjectScopeService>().scope.launch {
      when (val result = host.setSourceRoot(path, !marked)) {
        is Result.Failure -> ErrorSink().emit(PyErrorDetail(result.error))
        is Result.Success -> Unit
      }
    }
  }

  private fun selection(e: AnActionEvent): Pair<LightHost, Path>? {
    val project = e.project ?: return null
    val dir = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.singleOrNull() ?: return null
    if (!dir.isValid || !dir.isDirectory || !dir.isInLocalFileSystem) return null
    val host = project.getServiceIfCreated(PyProjectGraphService::class.java)?.host as? LightHost ?: return null
    return host to (dir.toNioPathOrNull() ?: return null)
  }
}
