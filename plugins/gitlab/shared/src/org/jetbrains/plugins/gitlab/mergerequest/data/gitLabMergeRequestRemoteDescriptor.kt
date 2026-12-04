// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import git4idea.remote.hosting.GitRemoteUrl
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.remote.hosting.createHostedGitRepositoryRemote
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates

/**
 * Creates the descriptor of the remote for this project.
 * The descriptor uses the host of [defaultCoordinates], so it also matches a remote with an SSH alias.
 */
fun GitLabMergeRequestFullDetails.ProjectDetails.getRemoteDescriptor(defaultCoordinates: GitRemoteUrl): HostedGitRepositoryRemote =
  createHostedGitRepositoryRemote(path.owner, path.fullPath(), httpUrlToRepo, sshUrlToRepo, defaultCoordinates)

/**
 * Creates the request to resolve the conflicts of the merge request locally: its source branch is the head, and its
 * target branch is the base. Returns `null` when the merge request has no source project.
 * The descriptors of the remotes use the host of [defaultCoordinates].
 */
fun GitLabMergeRequestFullDetails.getResolveConflictsCoordinates(defaultCoordinates: GitRemoteUrl): ResolveConflictsLocallyCoordinates? {
  val sourceProject = sourceProject ?: return null
  return ResolveConflictsLocallyCoordinates(sourceProject.getRemoteDescriptor(defaultCoordinates), sourceBranch,
                                            targetProject.getRemoteDescriptor(defaultCoordinates), targetBranch)
}
