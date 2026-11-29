// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import git4idea.GitRemoteBranch
import git4idea.push.GitSpecialRefRemoteBranch
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.remote.hosting.GitRemoteUrl
import git4idea.remote.hosting.HostedGitRepositoryRemote
import git4idea.remote.hosting.createHostedGitRepositoryRemote
import git4idea.remote.hosting.ui.ResolveConflictsLocallyCoordinates
import git4idea.repo.GitRemote

/**
 * Creates the descriptor of the remote for this project.
 * The descriptor uses the host of [defaultCoordinates], so it also matches a remote with an SSH alias.
 */
fun GitLabMergeRequestFullDetails.ProjectDetails.getRemoteDescriptor(defaultCoordinates: GitRemoteUrl): HostedGitRepositoryRemote =
  createHostedGitRepositoryRemote(path.owner, path.fullPath(), httpUrlToRepo, sshUrlToRepo, defaultCoordinates)

fun GitLabMergeRequestFullDetails.getSourceRemoteDescriptor(defaultCoordinates: GitRemoteUrlCoordinates): HostedGitRepositoryRemote? =
  sourceProject?.getRemoteDescriptor(defaultCoordinates)

fun GitLabMergeRequestFullDetails.getTargetRemoteDescriptor(defaultCoordinates: GitRemoteUrlCoordinates): HostedGitRepositoryRemote =
  targetProject.getRemoteDescriptor(defaultCoordinates)

/**
 * Gets a special remote ref for the head of the merge request.
 * This special reference does not represent a remote branch,
 * only a reference to the last commit of the MR.
 *
 * https://gitlab.com/gitlab-org/gitlab-foss/-/issues/47110
 */
fun GitLabMergeRequestFullDetails.getSpecialRemoteBranchForHead(remote: GitRemote): GitRemoteBranch =
  GitSpecialRefRemoteBranch("refs/merge-requests/${iid}/head", remote)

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
