// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import git4idea.remote.GitRemoteUrlCoordinates
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
interface HostedGitRepositoryMapping : HostedGitRemoteMapping {
  val remote: GitRemoteUrlCoordinates

  /**
   * Gives [remote] as the shared [GitRemoteUrl].
   * The getter is a default method of this interface, so a mapping that a plugin compiled before [HostedGitRemoteMapping] inherits it.
   */
  override val remoteUrl: GitRemoteUrl
    get() = remote
}
