// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import com.intellij.openapi.util.NlsSafe
import git4idea.repo.GitRemote
import org.jetbrains.annotations.ApiStatus

/**
 * Holds one URL of a git remote and the remote itself.
 * It does not hold the repository of the remote, so the frontend can use it.
 * The backend `GitRemoteUrlCoordinates` implements it and adds the `GitRepository`.
 */
@ApiStatus.Experimental
interface GitRemoteUrl {
  @get:NlsSafe
  val url: String
  val remote: GitRemote
}
