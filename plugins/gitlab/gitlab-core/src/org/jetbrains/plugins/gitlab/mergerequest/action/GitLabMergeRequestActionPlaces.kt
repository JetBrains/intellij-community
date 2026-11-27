// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.action

import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object GitLabMergeRequestActionPlaces {
  const val LIST_POPUP: String = "GitLabMergeRequestListPopup"
  const val DETAILS_POPUP: String = "GitLabMergeRequestDetailsPopup"
  const val CHANGES_TREE_POPUP: String = "GitLabMergeRequestChangesTreePopup"
}