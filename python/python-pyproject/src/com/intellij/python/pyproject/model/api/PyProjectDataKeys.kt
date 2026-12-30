// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.api

import com.intellij.openapi.actionSystem.DataKey
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object PyProjectDataKeys {
  /**
   * The [PyProject] of the context, as it is now. A data rule gives it from the module or the selected file. The value is
   * lazy, because the module of the context is often lazy too. `actionPerformed` can read it on the EDT. An `update` on
   * the EDT gets no value, so use [com.intellij.openapi.actionSystem.ActionUpdateThread.BGT].
   */
  @JvmField
  val PY_PROJECT: DataKey<PyProject> = DataKey.create("python.pyProject")
}
