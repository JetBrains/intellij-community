// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.TechnologyFilterListener
import com.intellij.openapi.project.Project

/** Collects the inlay hints of a project again when the inlay providers that apply to it change. */
internal class InlayHintsTechnologyFilterListener : TechnologyFilterListener {
  override fun applicabilityChanged(project: Project) {
    ApplicationManager.getApplication().invokeLater(
      {
        InlayHintsRefresher.refreshAll(project, "Technologies of the project changed")
      }, project.disposed)
  }
}
