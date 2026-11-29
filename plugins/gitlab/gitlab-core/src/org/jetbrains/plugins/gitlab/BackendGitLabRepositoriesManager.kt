// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping

/**
 * The shared mappings of the backend, which [GitLabProjectsManager] discovers.
 */
internal class BackendGitLabRepositoriesManager(project: Project) : GitLabRepositoriesManager {
  override val knownRepositoriesState: StateFlow<Set<GitLabRemoteMapping>> =
    project.service<GitLabProjectsManager>().knownRepositoriesState
}
