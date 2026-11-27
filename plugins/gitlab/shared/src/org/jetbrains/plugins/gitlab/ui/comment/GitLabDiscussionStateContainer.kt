// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui.comment

import com.intellij.collaboration.async.stateFlowOf
import kotlinx.coroutines.flow.StateFlow

data class GitLabDiscussionStateContainer(
  val resolved: StateFlow<Boolean>,
  val outdated: StateFlow<Boolean>
) {
  companion object {
    val DEFAULT: GitLabDiscussionStateContainer = GitLabDiscussionStateContainer(stateFlowOf(false), stateFlowOf(false))
  }
}