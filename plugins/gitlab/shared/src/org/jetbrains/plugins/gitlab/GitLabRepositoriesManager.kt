// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab

import git4idea.remote.hosting.HostedGitRepositoriesManager
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping

/**
 * The GitLab projects of the git remotes of the project, as shared mappings.
 * It reads no git repository, so the frontend can use it.
 *
 * The backend registers this project service.
 */
@ApiStatus.Internal
interface GitLabRepositoriesManager : HostedGitRepositoriesManager<GitLabRemoteMapping>
