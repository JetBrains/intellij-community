// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import org.jetbrains.annotations.ApiStatus

/**
 * Maps a repository on a hosting server to the git remote URL that points to it.
 * It does not hold a git repository, so the frontend can use it.
 * The backend `HostedGitRepositoryMapping` extends it with a `remote` that holds the `GitRepository`, and gives [remoteUrl] from it.
 */
@ApiStatus.Experimental
interface HostedGitRemoteMapping {
  val repository: HostedRepositoryCoordinates
  val remoteUrl: GitRemoteUrl
}
