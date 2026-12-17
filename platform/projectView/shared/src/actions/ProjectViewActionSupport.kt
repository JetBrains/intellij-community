// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.actions

import com.intellij.ide.projectView.NodeSortKey
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.platform.projectView.settings.NestingRuleDTO
import com.intellij.platform.projectView.settings.ProjectViewPaneOptionDTO
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsStateDTO
import com.intellij.platform.projectView.window.ProjectViewToolWindowService
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface ProjectViewActionSupport {
  companion object {
    @JvmStatic fun getInstance(project: Project): ProjectViewActionSupport = ProjectViewToolWindowService.getInstance(project).getActionSupport()

    /**
     * Returns the action support of the split Project View, or `null` if the product has no [ProjectViewToolWindowService].
     *
     * Only the frontend module of the split Project View registers this service.
     * The shared module can be loaded without it, for example, in a backend product.
     */
    @JvmStatic fun getInstanceOrNull(project: Project): ProjectViewActionSupport? {
      return project.serviceOrNull<ProjectViewToolWindowService>()?.getActionSupport()
    }
  }

  fun getActionState(): ProjectViewPaneSettingsStateDTO?

  fun getActionStateFlow(): Flow<ProjectViewPaneSettingsStateDTO?>

  fun requestOptionValueChange(option: ProjectViewPaneOptionDTO, newValue: Boolean)

  fun requestSortKeyChange(sortKey: NodeSortKey)

  fun requestFileNestingChange(fileNestingOn: Boolean, activeRules: List<NestingRuleDTO>)
}
