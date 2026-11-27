// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.editor

import com.intellij.collaboration.ui.codereview.editor.CodeReviewInlayModel
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewTrackableItemViewModel
import com.intellij.collaboration.util.Hideable
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.ui.comment.GitLabMergeRequestDiscussionViewModel
import org.jetbrains.plugins.gitlab.ui.comment.GitLabNoteViewModel
import org.jetbrains.plugins.gitlab.ui.comment.NewGitLabNoteViewModel

@ApiStatus.Internal
sealed interface GitLabMergeRequestEditorMappedComponentModel : CodeReviewInlayModel.Ranged {
  val vm: CodeReviewTrackableItemViewModel

  abstract class Discussion<VM : GitLabMergeRequestDiscussionViewModel>(override val vm: VM)
    : GitLabMergeRequestEditorMappedComponentModel, Hideable {
    final override val key: Any = vm.id
    final override val hiddenState: MutableStateFlow<Boolean> = MutableStateFlow(false)
    final override fun setHidden(hidden: Boolean) {
      hiddenState.value = hidden
    }
  }

  abstract class DraftNote<VM : GitLabNoteViewModel>(override val vm: VM)
    : GitLabMergeRequestEditorMappedComponentModel, Hideable {
    final override val key: Any = vm.id
    final override val hiddenState: MutableStateFlow<Boolean> = MutableStateFlow(false)
    final override fun setHidden(hidden: Boolean) {
      hiddenState.value = hidden
    }
  }

  abstract class NewDiscussion<VM : NewGitLabNoteViewModel>(override val vm: VM) : GitLabMergeRequestEditorMappedComponentModel,
                                                                                   CodeReviewInlayModel.Ranged.Adjustable {
    abstract fun cancel()
  }
}