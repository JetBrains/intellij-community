// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import kotlinx.coroutines.flow.StateFlow

interface HostedGitRepositoriesManager<M : HostedGitRemoteMapping> {
  val knownRepositoriesState: StateFlow<Set<M>>
}