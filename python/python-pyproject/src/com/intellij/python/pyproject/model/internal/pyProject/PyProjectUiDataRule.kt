// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.pyProject

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshot
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.UiDataRule
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.python.pyproject.model.internal.host.PY_LIGHT_HOST_KEY
import com.jetbrains.python.project.findPyProjectForFile
import com.jetbrains.python.project.pyProject

/** Gives [PyProjectDataKeys.PY_PROJECT] from the module or the selected file. */
internal class PyProjectUiDataRule : UiDataRule {
  override fun uiDataSnapshot(sink: DataSink, snapshot: DataSnapshot) {
    sink.lazyValue(PyProjectDataKeys.PY_PROJECT) { context ->
      if (Registry.`is`(PY_LIGHT_HOST_KEY, false)) {
        val project = context[CommonDataKeys.PROJECT]
        val file = context[CommonDataKeys.VIRTUAL_FILE]
        if (project != null && !project.isDefault && !project.isDisposed && file != null) {
          return@lazyValue project.findPyProjectForFile(file)
        }
      }
      context[PlatformCoreDataKeys.MODULE]?.pyProject
    }
  }
}
