// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.util

import com.intellij.platform.vcs.impl.shared.RepositoryId
import git4idea.remote.hosting.HostedGitRemoteMapping
import git4idea.ui.branch.GitRemoteMappingData
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates

/**
 * Maps a GitLab project to the git remote URL that points to it.
 * It holds no git repository, so the frontend can use it.
 * The backend `GitLabProjectMapping` implements it.
 */
@ApiStatus.Internal
interface GitLabRemoteMapping : HostedGitRemoteMapping, GitRemoteMappingData {
  override val repository: GitLabProjectCoordinates

  /**
   * The id of the local git repository that has the remote of [remoteUrl].
   * A remote name is unique only in one repository, so a lookup of a mapping by its remote also compares this id.
   */
  val repositoryId: RepositoryId

  companion object {
    /**
     * Gives a mapping with the coordinates of [repository] and the other members of [mapping].
     * The coordinates of a mapping come from the remote URL. After a rename of the project, the loaded project data has
     * other coordinates than the URL.
     * When the coordinates of [mapping] are equal to [repository], it gives [mapping] itself.
     */
    fun withRepository(mapping: GitLabRemoteMapping, repository: GitLabProjectCoordinates): GitLabRemoteMapping =
      if (mapping.repository == repository) mapping else GitLabRemoteMappingWithRepository(mapping, repository)
  }
}

private class GitLabRemoteMappingWithRepository(
  mapping: GitLabRemoteMapping,
  override val repository: GitLabProjectCoordinates,
) : GitLabRemoteMapping by mapping {
  override val repositoryPath: String
    get() = repository.projectPath.name
}
