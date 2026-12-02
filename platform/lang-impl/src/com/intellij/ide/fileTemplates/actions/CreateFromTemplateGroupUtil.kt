// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.fileTemplates.actions

import com.intellij.ide.fileTemplates.FileTemplate
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.openapi.progress.util.runWithCheckCanceled
import com.intellij.openapi.project.Project

// dispatches heavy loading IO on different thread with cancellable await
internal fun loadAllFileTemplatesForActions(project: Project): Array<out FileTemplate?> {
  return runWithCheckCanceled {
    val manager = FileTemplateManager.getInstance(project)
    manager.getAllTemplates()
  }
}