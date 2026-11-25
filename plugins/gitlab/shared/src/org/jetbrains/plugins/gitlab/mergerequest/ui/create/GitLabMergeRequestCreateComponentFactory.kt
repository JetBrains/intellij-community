// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.create

import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.ui.CollaborationToolsUIUtil
import com.intellij.collaboration.ui.LabeledListComponentsFactory
import com.intellij.collaboration.ui.SingleValueModel
import com.intellij.collaboration.ui.VerticalListPanel
import com.intellij.collaboration.ui.bindValueIn
import com.intellij.collaboration.ui.codereview.commits.CodeReviewCommit
import com.intellij.collaboration.ui.codereview.commits.CommitsBrowserComponentBuilder
import com.intellij.collaboration.ui.codereview.create.CodeReviewCreateReviewLayoutBuilder
import com.intellij.collaboration.ui.codereview.create.CodeReviewCreateReviewUIUtil
import com.intellij.collaboration.ui.codereview.create.CodeReviewTitleDescriptionComponentFactory
import com.intellij.collaboration.ui.util.bindSelectedIn
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.project.Project
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.launchOnShow
import git4idea.GitBranch
import git4idea.GitRemoteBranch
import git4idea.ui.branch.MergeDirectionComponentFactory
import git4idea.ui.branch.MergeDirectionModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.BranchState
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.GitLabMergeRequestCreateDirectionModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.GitLabMergeRequestCreateTitleGenerationViewModel
import org.jetbrains.plugins.gitlab.mergerequest.ui.create.model.GitLabMergeRequestCreateViewModel
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping
import org.jetbrains.plugins.gitlab.util.GitLabStatistics
import javax.swing.JComponent

internal object GitLabMergeRequestCreateComponentFactory {
  fun create(project: Project, cs: CoroutineScope, createVm: GitLabMergeRequestCreateViewModel): JComponent {
    val directionModel = GitLabMergeRequestCreateDirectionModel(createVm)
    cs.launch(start = CoroutineStart.UNDISPATCHED) {
      createVm.branchState.filterNotNull().collect { branchState ->
        directionModel.baseBranch = branchState.baseBranch
        directionModel.setHead(branchState.baseRepo, branchState.headBranch)
        // The form puts the head branch in the base project, so the view model gets the direction that the form shows.
        val shownState = BranchState.fromDirectionModel(directionModel)
        if (shownState != branchState) {
          createVm.updateBranchState(shownState)
        }
      }
    }

    val directionSelector = createDirectionSelector(UserChoiceDirectionModel(directionModel) {
      GitLabStatistics.logMrCreationBranchesChanged(project)
      createVm.updateBranchState(BranchState.fromDirectionModel(directionModel))
    })
    val commitsLoadingPanel = createCommitsPanel(cs, createVm)
    val textPanel = cs.createTextPanel(project, createVm)
    val metadataPanel = createMetadataPanel(createVm)
    val togglesPanel = createTogglesPanel(createVm)
    val statusPanel = GitLabMergeRequestCreateStatusComponentFactory.create(cs, createVm)
    val actionsPanel = GitLabMergeRequestCreateActionsComponentFactory.create(project, cs, createVm)
    val statusAndActionsPanel = VerticalListPanel(10).apply {
      add(statusPanel)
      add(actionsPanel)
    }

    return CodeReviewCreateReviewLayoutBuilder()
      .addComponent(directionSelector, zeroMinWidth = true)
      .addComponent(commitsLoadingPanel, stretchYWithWeight = 0.5f, withoutBorder = true)
      .addSeparator()
      .addComponent(textPanel, zeroMinWidth = true, stretchYWithWeight = 0.3f, withoutBorder = true)
      .addSeparator()
      .addComponent(metadataPanel, zeroMinWidth = true)
      .addSeparator()
      .addComponent(togglesPanel, zeroMinWidth = true)
      .addSeparator()
      .addComponent(statusAndActionsPanel, withListBackground = false)
      .build()
  }

  private fun createTogglesPanel(vm: GitLabMergeRequestCreateViewModel) =
    panel {
      row {
        checkBox(GitLabBundle.message("merge.request.create.squash.commits"))
          .applyToComponent {
            launchOnShow("Checkbox state binding") {
              bindSelectedIn(this, vm.squashBeforeMerge, vm::setSquashBeforeMerge)
            }
          }
          .enabled(!vm.squashBeforeMergeReadOnly)
      }
      row {
        checkBox(GitLabBundle.message("merge.request.create.delete.source.branch"))
          .applyToComponent {
            launchOnShow("Checkbox state binding") {
              bindSelectedIn(this, vm.removeSourceBranch, vm::setRemoveSourceBranch)
            }
          }
      }
    }

  private fun CoroutineScope.createTextPanel(project: Project, createVm: GitLabMergeRequestCreateViewModel): JComponent {
    val cs = this
    val titleEditor = CodeReviewTitleDescriptionComponentFactory.createTitleEditorIn(project, cs, createVm, GitLabBundle.message("merge.request.create.title.placeholder"))
    val descriptionEditor = CodeReviewTitleDescriptionComponentFactory.createDescriptionEditorIn(project, cs, createVm, GitLabBundle.message("merge.request.create.description.placeholder"))
    val textPanel = CodeReviewTitleDescriptionComponentFactory.createIn(cs, createVm, titleEditor, descriptionEditor)
    return wrapTitleEditorWithGenerateActions(createVm, textPanel)
  }

  private fun CoroutineScope.wrapTitleEditorWithGenerateActions(
    createVm: GitLabMergeRequestCreateViewModel,
    editor: JComponent,
  ): JComponent {
    val wrappedEditor = UiDataProvider.wrapComponent(editor) {
      it[GitLabMergeRequestCreateTitleGenerationViewModel.DATA_KEY] = createVm.titleGenerationVm.value
    }

    val actionManager = ActionManager.getInstance()
    val actionGroup = actionManager.getAction("GitLab.Merge.Request.Create.Title.Actions") as ActionGroup
    val toolbar = actionManager.createActionToolbar("MrCreationTitle", actionGroup, true).apply {
      targetComponent = wrappedEditor
    }

    // Force an action's update with new values for commits and generating state
    launch {
      createVm.titleGenerationVm.collect {
        if (it == null) {
          toolbar.updateActionsAsync()
          return@collect
        }

        it.isGenerating.collect {
          toolbar.updateActionsAsync()
        }
      }
    }

    return CodeReviewCreateReviewUIUtil.createGenerationToolbarOverlay(wrappedEditor, toolbar)
  }

  private fun createDirectionSelector(directionModel: MergeDirectionModel<GitLabRemoteMapping>): JComponent {
    return MergeDirectionComponentFactory(
      directionModel,
      getBaseRepoPresentation = { model ->
        val branch = model.baseBranch ?: return@MergeDirectionComponentFactory null
        val headRepoPath = model.headRepo?.repository?.projectPath
        val baseRepoPath = model.baseRepo.repository.projectPath

        val withOwner = headRepoPath != null && baseRepoPath != headRepoPath
        "${baseRepoPath.fullPath(withOwner)}:${branch.name}"
      },
      getHeadRepoPresentation = { model ->
        val branch = model.headBranch ?: return@MergeDirectionComponentFactory null
        val headRepoPath = model.headRepo?.repository?.projectPath ?: return@MergeDirectionComponentFactory null
        val baseRepoPath = model.baseRepo.repository.projectPath

        val withOwner = baseRepoPath != headRepoPath
        "${headRepoPath.fullPath(withOwner)}:${branch.name}"
      }
    ).create()
  }

  private fun createCommitsPanel(cs: CoroutineScope, createVm: GitLabMergeRequestCreateViewModel): JComponent {
    val commitsModel = SingleValueModel(emptyList<CodeReviewCommit>()).apply {
      bindValueIn(cs, createVm.commits.filterNotNull().map { result -> result.getOrDefault(emptyList()) })
    }
    val commitsPanel = CommitsBrowserComponentBuilder(commitsModel)
      .setCustomCommitRenderer(CodeReviewCreateReviewUIUtil.createCommitListCellRenderer())
      .setEmptyCommitListText(GitLabBundle.message("merge.request.create.commits.empty.text"))
      .create()

    return CollaborationToolsUIUtil.wrapWithProgressStripe(cs, createVm.commits.mapState { it == null }, commitsPanel)
  }

  private fun createMetadataPanel(createVm: GitLabMergeRequestCreateViewModel): JComponent {
    val lists = buildList {
      add(GitLabMergeRequestCreateMetadataComponentFactory.createAssigneesListPanelHandle(createVm))
      add(GitLabMergeRequestCreateMetadataComponentFactory.createReviewersListPanelHandle(createVm))
      add(GitLabMergeRequestCreateMetadataComponentFactory.createLabelsListPanelHandle(createVm))
    }

    return LabeledListComponentsFactory.createGrid(lists)
  }

  /**
   * The direction model of the selector. It calls [onUserChoice] after each branch that the user chooses.
   * The view model sets the direction in [model] directly, so it does not call [onUserChoice].
   */
  private class UserChoiceDirectionModel(
    private val model: MergeDirectionModel<GitLabRemoteMapping>,
    private val onUserChoice: () -> Unit,
  ) : MergeDirectionModel<GitLabRemoteMapping> by model {
    override var baseBranch: GitRemoteBranch?
      get() = model.baseBranch
      set(value) {
        model.baseBranch = value
        onUserChoice()
      }

    override fun setHead(repo: GitLabRemoteMapping?, branch: GitBranch?) {
      model.setHead(repo, branch)
      onUserChoice()
    }
  }
}