// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.settings

import com.intellij.lombok.shared.LombokBundle
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

internal class ProjectSettingsPage(private val project: Project)
  : BoundConfigurable(LombokBundle.message("plugin.settings.title")), SearchableConfigurable {

  override fun getId(): String = "lombok"

  override fun createPanel(): DialogPanel = panel {
    row {
      checkBox(LombokBundle.message("checkbox.settings.jps.fix"))
        .bindSelected(
          { ProjectSettings.isEnabled(project, ProjectSettings.IS_LOMBOK_JPS_FIX_ENABLED) },
          { ProjectSettings.setEnabled(project, ProjectSettings.IS_LOMBOK_JPS_FIX_ENABLED, it) },
        )
    }
  }
}
