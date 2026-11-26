// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.editor

import com.intellij.collaboration.async.collectScoped
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapScoped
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
import com.intellij.collaboration.util.HashingUtil
import com.intellij.collaboration.util.getOrNull
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.EdtImmediate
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
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.github.pullrequest.config.GithubPullRequestsProjectUISettings
import org.jetbrains.plugins.github.pullrequest.ui.GHPRProjectViewModel

@OptIn(ExperimentalCoroutinesApi::class)
@Service(Service.Level.PROJECT)
internal class GHPRReviewInEditorController(private val project: Project, private val cs: CoroutineScope) {
  private val commentNavigator = CodeReviewCommentNavigator(project)

  internal class InstallerListener : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
      val editor = event.editor
      editor.project?.service<GHPRReviewInEditorController>()?.setupReview(editor)
    }
  }

  private fun setupReview(editor: Editor) {
    if (editor !is EditorEx) return
    if (!isPotentialEditor(editor)) return
    val file = editor.virtualFile ?: return

    val actionManager = ActionManager.getInstance()

    val editorDisposable = Disposer.newDisposable().also {
      EditorUtil.disposeWithEditor(editor, it)
    }

    cs.launch(Dispatchers.EDT) {
      val settings = project.serviceAsync<GithubPullRequestsProjectUISettings>()
      project.serviceAsync<GHPRProjectViewModel>().connectedProjectVm
        .flatMapLatest { projectVm ->
          projectVm?.prOnCurrentBranch?.mapScoped {
            val id = it?.getOrNull() ?: return@mapScoped null
            projectVm.acquireEditorReviewViewModel(id, this)
          } ?: flowOf(null)
        }.collectLatest { reviewVm ->
          reviewVm?.getViewModelFor(file)?.collectScoped { fileVm ->
            if (fileVm != null) supervisorScope {
              launchNow {
                ReviewInEditorUtil.showReviewToolbarWithActions(
                  reviewVm, editor,
                  actionManager.getAction("CodeReview.PreviousComment"),
                  actionManager.getAction("CodeReview.NextComment"),
                )
              }

              launchNow {
                try {
                  editor.putUserData(GHPRReviewFileEditorViewModel.KEY, fileVm)
                  awaitCancellation()
                }
                finally {
                  editor.putUserData(GHPRReviewFileEditorViewModel.KEY, null)
                }
              }

              val enabledFlow = reviewVm.discussionsViewOption.map { it != DiscussionsViewOption.DONT_SHOW }
              val syncedFlow = reviewVm.updateRequired.map { !it }

              combine(enabledFlow, syncedFlow) { enabled, synced -> enabled && synced }.distinctUntilChanged().collectLatest { enabled ->
                if (enabled) showReview(project, settings, fileVm, editor, commentNavigator)
              }
            }
          }
        }
    }.cancelOnDispose(editorDisposable)
  }

  companion object {
    private fun isPotentialEditor(editor: Editor): Boolean = editor.editorKind == EditorKind.MAIN_EDITOR && editor.virtualFile != null
  }
}

private suspend fun showReview(
  project: Project,
  settings: GithubPullRequestsProjectUISettings,
  fileVm: GHPRReviewFileEditorViewModel,
  editor: EditorEx,
  commentNavigator: CodeReviewCommentNavigator,
): Nothing {
  withContext(Dispatchers.EdtImmediate) {
    val reviewHeadContent = fileVm.originalContent.mapNotNull { it?.result?.getOrThrow() }.first()
    val cs = this
    val model = createReviewModel(cs, commentNavigator, project, settings, fileVm, editor)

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
      editor.renderInlays(model.inlays, HashingUtil.mappingStrategy(GHPREditorMappedComponentModel::key)) { inlayModel ->
        createRenderer(editor, inlayModel, activeRangesTracker).also { inlayRenderer ->
          launch {
            CodeReviewEditorInlayRangeOutlineUtils.showInlayOutline(editor, model, inlayModel, inlayRenderer, activeRangesTracker)
          }
        }
      }
    }

    try {
      editor.putUserData(CodeReviewCommentableEditorModel.KEY, model)
      editor.putUserData(CodeReviewNavigableEditorViewModel.KEY, model)
      awaitCancellation()
    }
    finally {
      editor.putUserData(CodeReviewCommentableEditorModel.KEY, null)
      editor.putUserData(CodeReviewNavigableEditorViewModel.KEY, null)
    }
  }
}

@VisibleForTesting
internal fun createReviewModel(
  cs: CoroutineScope,
  commentNavigator: CodeReviewCommentNavigator,
  project: Project,
  settings: GithubPullRequestsProjectUISettings,
  fileVm: GHPRReviewFileEditorViewModel,
  editor: Editor,
): GHPRReviewFileEditorModel =
  GHPRReviewFileEditorModel(cs, project, settings, fileVm, commentNavigator.forEditor(editor))
