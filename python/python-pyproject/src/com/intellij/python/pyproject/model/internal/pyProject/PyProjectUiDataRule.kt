// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.pyProject

import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshot
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.UiDataRule
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.jetbrains.python.project.pyProject

/** Gives [PyProjectDataKeys.PY_PROJECT] from the module of the context. */
internal class PyProjectUiDataRule : UiDataRule {
  override fun uiDataSnapshot(sink: DataSink, snapshot: DataSnapshot) {
    sink.lazyValue(PyProjectDataKeys.PY_PROJECT) { it[PlatformCoreDataKeys.MODULE]?.pyProject }
  }
}
