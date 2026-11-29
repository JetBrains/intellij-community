// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping

/**
 * Gives the local git repository of a GitLab mapping.
 *
 * The backend registers this project service.
 */
@ApiStatus.Internal
interface GitLabLocalRepositoryProvider {
  /**
   * The local repository of the remote of [mapping].
   * It returns `null` when the project has no git repository with the [GitLabRemoteMapping.repositoryId] of [mapping],
   * or when that repository has no remote with the name of the remote of [mapping].
   * It runs no git command.
   */
  fun getLocalRepository(mapping: GitLabRemoteMapping): GitLabLocalRepository?
}
