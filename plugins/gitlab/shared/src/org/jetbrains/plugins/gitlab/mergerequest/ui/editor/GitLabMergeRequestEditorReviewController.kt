// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.editor

import com.intellij.collaboration.async.collectScoped
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.ui.codereview.diff.DiscussionsViewOption
import com.intellij.collaboration.ui.codereview.editor.CodeReviewActiveRangesTracker
import com.intellij.collaboration.ui.codereview.editor.CodeReviewCommentNavigator
import com.intellij.collaboration.ui.codereview.editor.CodeReviewCommentableEditorModel
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorGutterChangesRenderer
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorGutterControlsRenderer
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorInlayRangeOutlineUtils
import com.intellij.collaboration.ui.codereview.editor.CodeReviewNavigableEditorViewModel
import com.intellij.collaboration.ui.codereview.editor.ReviewInEditorUtil
import com.intellij.collaboration.ui.codereview.editor.renderInlays
import com.intellij.collaboration.ui.icon.IconsProvider
import com.intellij.collaboration.util.HashingUtil
import com.intellij.collaboration.util.getOrNull
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.cancelOnDispose
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.data.GitLabImageLoader
import org.jetbrains.plugins.gitlab.mergerequest.GitLabReviewSettings
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestParsedChanges
import org.jetbrains.plugins.gitlab.mergerequest.ui.GitLabProjectViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.editor.GitLabMergeRequestEditorReviewViewModel.FileReviewState
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import org.jetbrains.plugins.gitlab.util.GitLabStatistics

@OptIn(ExperimentalCoroutinesApi::class)
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class GitLabMergeRequestEditorReviewController(private val project: Project, private val cs: CoroutineScope) {
  private val commentNavigator = CodeReviewCommentNavigator(project)

  internal class InstallerListener : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
      val editor = event.editor
      editor.project?.service<GitLabMergeRequestEditorReviewController>()?.setupReview(editor)
    }
  }

  private fun setupReview(editor: Editor) {
    if (editor !is EditorEx) return
    if (!isPotentialEditor(editor)) return
    val file = editor.virtualFile ?: return

    val editorDisposable = Disposer.newDisposable().also {
      EditorUtil.disposeWithEditor(editor, it)
    }

    cs.launch(Dispatchers.EDT) {
      project.service<GitLabProjectViewModel>().connectedProjectVm
        .flatMapLatest {
          it?.currentMergeRequestReviewVm ?: flowOf(null)
        }.collectLatest { reviewVm ->
          reviewVm?.getFileStateFlow(file)?.collectScoped { fileState ->
            when (fileState) {
              is FileReviewState.ReviewEnabled -> showReview(reviewVm, fileState.vm, editor)
              is FileReviewState.ReviewDisabled -> showDiffUnavailableWarning(reviewVm, editor, fileState.reason)
              FileReviewState.NotInReview -> return@collectScoped
            }
          }
        }
    }.cancelOnDispose(editorDisposable)
  }

  private suspend fun showReview(
    reviewVm: GitLabMergeRequestEditorReviewViewModel,
    fileVm: GitLabMergeRequestEditorReviewFileViewModel,
    editor: EditorEx,
  ): Nothing {
    supervisorScope {
      val actionManager = serviceAsync<ActionManager>()
      launchNow {
        ReviewInEditorUtil.showReviewToolbarWithActions(
          reviewVm, editor,
          actionManager.getAction("CodeReview.PreviousComment"),
          actionManager.getAction("CodeReview.NextComment"),
        )
      }

      val enabledFlow = reviewVm.discussionsViewOption.map { it != DiscussionsViewOption.DONT_SHOW }
      val syncedFlow = reviewVm.hasIncomingCommits.map { it?.getOrNull() != true }
      combine(enabledFlow, syncedFlow) { enabled, synced -> enabled && synced }.distinctUntilChanged().collectLatest { enabled ->
        if (enabled) showReview(fileVm, editor)
      }
      awaitCancellation()
    }
  }

  private suspend fun showDiffUnavailableWarning(
    reviewVm: GitLabMergeRequestEditorReviewViewModel,
    editor: Editor,
    reason: GitLabMergeRequestParsedChanges.EmptyPatchReason,
  ): Nothing {
    val actionManager = serviceAsync<ActionManager>()
    ReviewInEditorUtil.showReviewToolbarWithWarning(
      reviewVm, editor,
      actionManager.getAction("CodeReview.PreviousComment"),
      actionManager.getAction("CodeReview.NextComment")
    ) {
      when (reason) {
        GitLabMergeRequestParsedChanges.EmptyPatchReason.TOO_LARGE -> GitLabBundle.message("merge.request.editor.too.large.warning")
        GitLabMergeRequestParsedChanges.EmptyPatchReason.COLLAPSED_NO_LOCAL -> GitLabBundle.message("merge.request.editor.collapsed.warning")
        GitLabMergeRequestParsedChanges.EmptyPatchReason.UNKNOWN -> GitLabBundle.message("merge.request.editor.empty.patch.warning")
      }
    }
  }

  private suspend fun showReview(
    fileVm: GitLabMergeRequestEditorReviewFileViewModel,
    editor: EditorEx,
  ): Nothing {
    withContext(Dispatchers.EDT) {
      val settings = project.serviceAsync<GitLabReviewSettings>()
      val reviewHeadContent = fileVm.headContent.mapNotNull { it?.result?.getOrThrow() }.first()

      val model = createReviewModel(this, settings, fileVm, editor)

      launch(Dispatchers.EDT, CoroutineStart.UNDISPATCHED) {
        ReviewInEditorUtil.trackDocumentDiffSync(reviewHeadContent, editor.document, model::setPostReviewChanges)
      }

      launch(Dispatchers.EDT, CoroutineStart.UNDISPATCHED) {
        CodeReviewEditorGutterChangesRenderer.render(model, editor)
      }
      launch(Dispatchers.EDT, CoroutineStart.UNDISPATCHED) {
        CodeReviewEditorGutterControlsRenderer.render(model, editor)
      }
      launch(Dispatchers.EDT, CoroutineStart.UNDISPATCHED) {
        val activeRangesTracker = CodeReviewActiveRangesTracker()
        editor.renderInlays(
          model.inlays,
          HashingUtil.mappingStrategy(GitLabMergeRequestEditorMappedComponentModel::key)) { inlayModel ->
          createRenderer(editor, inlayModel, fileVm.avatarIconsProvider, fileVm.imageLoader, activeRangesTracker).also { inlayRenderer ->
            launch {
              CodeReviewEditorInlayRangeOutlineUtils.showInlayOutline(editor, model, inlayModel, inlayRenderer, activeRangesTracker)
            }
          }
        }
      }

      editor.putUserData(CodeReviewCommentableEditorModel.KEY, model)
      editor.putUserData(CodeReviewNavigableEditorViewModel.KEY, model)
      try {
        awaitCancellation()
      }
      finally {
        editor.putUserData(CodeReviewCommentableEditorModel.KEY, null)
        editor.putUserData(CodeReviewNavigableEditorViewModel.KEY, null)
      }
    }
  }

  @VisibleForTesting
  fun createReviewModel(
    cs: CoroutineScope,
    settings: GitLabReviewSettings,
    fileVm: GitLabMergeRequestEditorReviewFileViewModel,
    editor: Editor,
  ): GitLabMergeRequestEditorReviewUIModel =
    GitLabMergeRequestEditorReviewUIModel(cs, project, settings, fileVm, commentNavigator.forEditor(editor))

  private fun CoroutineScope.createRenderer(
    editor: Editor,
    inlayModel: GitLabMergeRequestEditorMappedComponentModel,
    avatarIconsProvider: IconsProvider<GitLabUserDTO>,
    imageLoader: GitLabImageLoader,
    activeRangesTracker: CodeReviewActiveRangesTracker,
  ) =
    when (inlayModel) {
      is GitLabMergeRequestEditorMappedComponentModel.Discussion<*> ->
        GitLabMergeRequestDiscussionInlayRenderer(this, project, editor, inlayModel, avatarIconsProvider,
                                                  imageLoader, activeRangesTracker,
                                                  GitLabStatistics.MergeRequestNoteActionPlace.EDITOR)
      is GitLabMergeRequestEditorMappedComponentModel.DraftNote<*> ->
        GitLabMergeRequestDraftNoteInlayRenderer(this, project, editor, inlayModel, avatarIconsProvider,
                                                 imageLoader, activeRangesTracker,
                                                 GitLabStatistics.MergeRequestNoteActionPlace.EDITOR)
      is GitLabMergeRequestEditorMappedComponentModel.NewDiscussion<*> ->
        GitLabMergeRequestNewDiscussionInlayRenderer(this, project, editor, inlayModel, avatarIconsProvider, activeRangesTracker,
                                                     GitLabStatistics.MergeRequestNoteActionPlace.EDITOR, inlayModel::cancel)

    }

  companion object {
    private fun isPotentialEditor(editor: Editor): Boolean = editor.editorKind == EditorKind.MAIN_EDITOR && editor.virtualFile != null
  }
}

