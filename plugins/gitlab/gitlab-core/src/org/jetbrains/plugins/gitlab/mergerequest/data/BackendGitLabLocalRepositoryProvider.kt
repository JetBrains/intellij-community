// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.dvcs.repo.repositoryId
import com.intellij.openapi.project.Project
import git4idea.GitUtil
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.repo.GitRepositoryManager
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping

/**
 * Gives a [GitLabGitLocalRepository] over the git repository of the project with the id of the mapping.
 */
internal class BackendGitLabLocalRepositoryProvider(private val project: Project) : GitLabLocalRepositoryProvider {
  override fun getLocalRepository(mapping: GitLabRemoteMapping): GitLabLocalRepository? {
    val repository = GitRepositoryManager.getInstance(project).repositories.find { it.repositoryId() == mapping.repositoryId }
                     ?: return null
    val remote = GitUtil.findRemoteByName(repository, mapping.remoteUrl.remote.name) ?: return null
    return GitLabGitLocalRepository(GitRemoteUrlCoordinates(mapping.remoteUrl.url, remote, repository))
  }
}
