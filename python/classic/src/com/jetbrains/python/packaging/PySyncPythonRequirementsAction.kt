// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import kotlinx.coroutines.launch


internal class PySyncPythonRequirementsAction : AnAction() {
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = e.getData(PyProjectDataKeys.PY_PROJECT) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val pyProject = e.getData(PyProjectDataKeys.PY_PROJECT) ?: return
    e.coroutineScope.launch { syncWithImports(pyProject) }
  }

  override fun getActionUpdateThread(): ActionUpdateThread {
    return ActionUpdateThread.BGT
  }
}