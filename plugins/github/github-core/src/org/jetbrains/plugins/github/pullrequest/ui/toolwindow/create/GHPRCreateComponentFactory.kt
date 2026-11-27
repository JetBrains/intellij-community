// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.toolwindow.create

import com.intellij.collaboration.async.awaitCancelling
import com.intellij.collaboration.async.collectScoped
import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.extensionListIn
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.ui.CollaborationToolsUIUtil
import com.intellij.collaboration.ui.CollaborationToolsUIUtil.defaultButton
import com.intellij.collaboration.ui.CollaborationToolsUIUtil.moveToCenter
import com.intellij.collaboration.ui.HorizontalListPanel
import com.intellij.collaboration.ui.LabeledListComponentsFactory
import com.intellij.collaboration.ui.LoadingLabel
import com.intellij.collaboration.ui.LoadingTextLabel
import com.intellij.collaboration.ui.RichTextHtmlPane
import com.intellij.collaboration.ui.SimpleHtmlPane
import com.intellij.collaboration.ui.VerticalListPanel
import com.intellij.collaboration.ui.codereview.avatar.Avatar
import com.intellij.collaboration.ui.codereview.changes.CodeReviewChangeListComponentFactory
import com.intellij.collaboration.ui.codereview.create.CodeReviewCreateReviewUIUtil
import com.intellij.collaboration.ui.codereview.create.CodeReviewTitleDescriptionComponentFactory
import com.intellij.collaboration.ui.codereview.details.CodeReviewDetailsCommitInfoComponentFactory
import com.intellij.collaboration.ui.codereview.details.CodeReviewDetailsCommitsComponentFactory
import com.intellij.collaboration.ui.codereview.details.CommitPresentation
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangeListViewModel
import com.intellij.collaboration.ui.codereview.list.error.ErrorStatusPanelFactory
import com.intellij.collaboration.ui.codereview.list.error.ErrorStatusPresenter
import com.intellij.collaboration.ui.codereview.list.search.ChooserPopupUtil
import com.intellij.collaboration.ui.codereview.list.search.PopupConfig
import com.intellij.collaboration.ui.codereview.list.search.ShowDirection
import com.intellij.collaboration.ui.util.bindContentIn
import com.intellij.collaboration.ui.util.bindEnabledIn
import com.intellij.collaboration.ui.util.gap
import com.intellij.collaboration.ui.util.popup.PopupItemPresentation
import com.intellij.collaboration.ui.util.swingAction
import com.intellij.collaboration.util.IncrementallyComputedValue
import com.intellij.collaboration.util.fold
import com.intellij.collaboration.util.getOrNull
import com.intellij.collaboration.util.onFailure
import com.intellij.collaboration.util.onInProgress
import com.intellij.collaboration.util.onSuccess
import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.EdtNoGetDataProvider
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.ui.messages.MessagesService
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.ScrollableContentBorder
import com.intellij.ui.Side
import com.intellij.ui.SideBorder
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.IconLabelButton
import com.intellij.ui.components.JBOptionButton
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.util.preferredWidth
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JLabelUtil
import com.intellij.util.ui.UIUtil
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcs.log.util.VcsUserUtil
import com.intellij.vcsUtil.showAbove
import git4idea.ui.branch.MergeDirectionComponentFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.miginfocom.layout.CC
import net.miginfocom.layout.LC
import net.miginfocom.swing.MigLayout
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.github.api.data.GHLabel
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequestRequestedReviewer
import org.jetbrains.plugins.github.exceptions.GHAPIExceptionUtil
import org.jetbrains.plugins.github.i18n.GithubBundle
import org.jetbrains.plugins.github.i18n.GithubBundle.message
import org.jetbrains.plugins.github.pullrequest.ui.toolwindow.create.GHPRCreateViewModel.BranchesCheckResult
import org.jetbrains.plugins.github.pullrequest.ui.toolwindow.create.GHPRCreateViewModel.CreationState
import org.jetbrains.plugins.github.ui.component.LabeledListPanelViewModel
import org.jetbrains.plugins.github.ui.icons.GHAvatarIconsProvider
import org.jetbrains.plugins.github.ui.util.GHUIUtil
import java.awt.BorderLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.ContainerEvent
import java.awt.event.ContainerListener
import java.util.Date
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants

private const val SIDE_GAPS_L = 12
private const val SIDE_GAPS_M = 8
private const val BUTTONS_GAP = 10
private const val STATUS_GAP = 8
private const val TEXT_LINK_GAP = 8

@OptIn(FlowPreview::class)
internal object GHPRCreateComponentFactory {

  fun createIn(cs: CoroutineScope, vm: GHPRCreateViewModel): JComponent = cs.create(vm)

  private fun CoroutineScope.create(vm: GHPRCreateViewModel): JComponent {
    val topPanel = JPanel(null).apply {
      isOpaque = false
      layout = MigLayout(LC().gridGap("0", "0").insets("0").flowY().fill())

      add(directionSelector(vm), CC().pushX().gap(SIDE_GAPS_L, SIDE_GAPS_L, SIDE_GAPS_M, SIDE_GAPS_M))
      add(changesPanel(vm).apply {
        border = IdeBorderFactory.createBorder(SideBorder.TOP)
      }, CC().grow().push())
    }

    val bottomPanel = JPanel(null).apply {
      isOpaque = false
      border = IdeBorderFactory.createBorder(SideBorder.TOP)

      layout = MigLayout(LC().gridGap("0", "0").insets("0").flowY().fill())

      add(textPanel(vm), CC().grow().push())
      add(metadataPanel(vm).apply {
        border = JBUI.Borders.compound(IdeBorderFactory.createBorder(SideBorder.TOP or SideBorder.BOTTOM),
                                       JBUI.Borders.empty(SIDE_GAPS_M, SIDE_GAPS_L))
      }, CC().growX().pushX())
      VerticalListPanel(10).apply {
        border = JBUI.Borders.empty(SIDE_GAPS_L - 2)
        add(statusPanel(vm))
        add(actionsPanel(vm))
      }.let {
        add(it, CC().pushX())
      }
    }

    launchNow {
      val uiCs = this
      try {
        vm.remoteBranchNameCallback = { suggestedName ->
          uiCs.async {
            getRemoteBranchName(vm, suggestedName)
          }.awaitCancelling()
        }
        awaitCancellation()
      }
      finally {
        vm.remoteBranchNameCallback = null
      }
    }

    return JBSplitter(true, 0.5f).apply {
      firstComponent = topPanel
      secondComponent = bottomPanel
      setHonorComponentsMinimumSize(true)
    }
  }

  private suspend fun getRemoteBranchName(vm: GHPRCreateViewModel, suggestedName: String): String =
    withContext(Dispatchers.EDT) {
      MessagesService.getInstance().showInputDialog(vm.project, null,
                                                    message("pull.request.create.input.remote.branch.name"),
                                                    message("pull.request.create.input.remote.branch.title"),
                                                    null, suggestedName, null, null,
                                                    message("pull.request.create.input.remote.branch.comment"))
      ?: run {
        cancel()
        awaitCancellation()
      }
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun CoroutineScope.textPanel(vm: GHPRCreateViewModel): JComponent {
    val cs = this
    val titleEditor = CodeReviewTitleDescriptionComponentFactory.createTitleEditorIn(vm.project, cs, vm, GithubBundle.message("pull.request.create.title"))
    val descriptionEditor = CodeReviewTitleDescriptionComponentFactory.createDescriptionEditorIn(vm.project, cs, vm, GithubBundle.message("pull.request.create.description"))
    val textPanel = CodeReviewTitleDescriptionComponentFactory.createIn(cs, vm, titleEditor, descriptionEditor)
    return Wrapper().apply {
      bindContentIn(cs, GHPRTitleAndDescriptionGeneratorExtension.EP_NAME.extensionListIn(cs)) { extensions ->
        if (extensions.isEmpty()) {
          return@bindContentIn textPanel
        }

        val extension = extensions.first()

        val wrappedTextPanel = UiDataProvider.wrapComponent(textPanel) {
          it[GHPRCreateTitleAndDescriptionGenerationViewModel.DATA_KEY] = vm.titleAndDescriptionGenerationVm.value
        }

        val actionManager = ActionManager.getInstance()
        val actionGroup = actionManager.getAction("GitHub.Pull.Request.Create.Title.Actions") as ActionGroup
        val toolbar = actionManager.createActionToolbar("GHCreationTitle", actionGroup, true).apply {
          targetComponent = wrappedTextPanel
        }

        // Force an action's update with every new value for commits and template
        cs.launch {
          vm.titleAndDescriptionGenerationVm.collect {
            if (it == null) {
              toolbar.updateActionsAsync()
              return@collect
            }

            it.isGenerating.collect {
              toolbar.updateActionsAsync()
            }
          }
        }

        cs.launchNow {
          vm.titleAndDescriptionGenerationVm.flatMapLatest { it?.generationFeedbackActivity ?: flowOf() }.collect {
            extension.onGenerationDone(vm.project, descriptionEditor, it)
          }
        }

        CodeReviewCreateReviewUIUtil.createGenerationToolbarOverlay(wrappedTextPanel, toolbar) {
          (descriptionEditor as EditorEx).scrollPane.verticalScrollBar.preferredWidth
        }
      }
    }
  }

  private fun CoroutineScope.directionSelector(vm: GHPRCreateViewModel): JComponent {
    val cs = this
    val directionModel = GHPRCreateMergeDirectionModel(cs, vm)
    return MergeDirectionComponentFactory(
      directionModel,
      { model ->
        with(model) {
          val branch = baseBranch ?: return@with null
          val headRepoPath = headRepo?.repository?.repositoryPath
          val baseRepoPath = baseRepo.repository.repositoryPath
          val showOwner = headRepoPath != null && baseRepoPath != headRepoPath
          baseRepo.repository.repositoryPath.toString(showOwner) + ":" + branch.nameForRemoteOperations
        }
      },

      { model ->
        with(model) {
          val branch = headBranch ?: return@with null
          val headRepoPath = headRepo?.repository?.repositoryPath ?: return@with null
          val baseRepoPath = baseRepo.repository.repositoryPath
          val showOwner = baseRepoPath != headRepoPath
          headRepoPath.toString(showOwner) + ":" + branch.name
        }
      }
    ).create()
  }

  @OptIn(FlowPreview::class)
  private fun CoroutineScope.changesPanel(vm: GHPRCreateViewModel): JComponent {
    val wrapper = Wrapper()
    val errorStatusPresenter = ErrorStatusPresenter.simpleHTML(message("pull.request.create.failed.to.load.commits"),
                                                               descriptionProvider = GHAPIExceptionUtil::getPresentableMessage)
    launchNow {
      vm.changesVm.debounce(50).collectScoped { changesResult ->
        val content = changesResult?.fold({ moveToCenter(LoadingTextLabel()) },
                                          { createChangesPanel(it) },
                                          { moveToCenter(ErrorStatusPanelFactory.create(it, errorStatusPresenter)) })
                      ?: SimpleHtmlPane(message("pull.request.create.select.branches")).let(CollaborationToolsUIUtil::moveToCenter)
        wrapper.setContent(content)
      }
    }
    return wrapper
  }

  private fun CoroutineScope.createChangesPanel(changesVm: GHPRCreateChangesViewModel?): JComponent {
    if (changesVm == null) {
      return HintPane(message("pull.request.does.not.contain.commits")).let(CollaborationToolsUIUtil::moveToCenter)
    }

    val cs = this
    val commits = CodeReviewDetailsCommitsComponentFactory
      .create(cs, changesVm, ::createCommitsPopupPresenter)
    val commitsDetails = CodeReviewDetailsCommitInfoComponentFactory
      .create(cs, changesVm.selectedCommit, ::createCommitsPopupPresenter, ::SimpleHtmlPane, ::RichTextHtmlPane)

    val commitsPanel = VerticalListPanel(SIDE_GAPS_M).apply {
      add(commits)
      add(commitsDetails)
      border = JBUI.Borders.empty(SIDE_GAPS_M, SIDE_GAPS_L)
    }

    val scrollPane = ScrollPaneFactory.createScrollPane(null, true).apply {
      horizontalScrollBarPolicy = ScrollPaneFactory.HORIZONTAL_SCROLLBAR_NEVER
    }
    ScrollableContentBorder.setup(scrollPane, Side.TOP)

    val panel = JPanel(BorderLayout()).apply {
      add(commitsPanel, BorderLayout.NORTH)
      add(scrollPane, BorderLayout.CENTER)
    }.also {
      DataManager.registerDataProvider(it, object : EdtNoGetDataProvider {
        override fun dataSnapshot(sink: DataSink) {
          sink[CodeReviewChangeListViewModel.DATA_KEY] = changesVm.commitChangesVm.value.changeListVm.value.getOrNull()
        }
      })
    }

    val errorStatusPresenter = ErrorStatusPresenter.simpleHTML(message("pull.request.create.failed.to.load.changes"),
                                                               descriptionProvider = GHAPIExceptionUtil::getPresentableMessage)
    cs.launchNow {
      changesVm.commitChangesVm.collectScoped { commitChangesVm ->
        commitChangesVm.changeListVm.debounce(50).collectScoped { changeListVmResult ->
          val content = changeListVmResult.fold({ moveToCenter(LoadingTextLabel()) },
                                                { createChangesPanel(it) },
                                                { moveToCenter(ErrorStatusPanelFactory.create(it, errorStatusPresenter)) })
          scrollPane.setViewportView(content)
          panel.revalidate()
          panel.repaint()
        }
      }
    }
    return panel
  }

  private fun CoroutineScope.createChangesPanel(changeListVm: CodeReviewChangeListViewModel): JComponent =
    CodeReviewChangeListComponentFactory.createIn(this, changeListVm, null,
                                                  message("pull.request.commit.does.not.contain.changes")).also {
      it.installPopupHandler(ActionManager.getInstance().getAction("Github.PullRequest.Changes.Popup") as ActionGroup)
    }

  private fun CoroutineScope.metadataPanel(vm: GHPRCreateViewModel): JComponent {
    val lists = buildList {
      add(createReviewersListPanelHandle(vm.reviewersVm, vm.avatarIconsProvider))
      add(createAssigneesListPanelHandle(vm.assigneesVm, vm.avatarIconsProvider))
      add(createLabelsListPanelHandle(vm.labelsVm))
    }

    return LabeledListComponentsFactory.createGrid(lists).apply {
      isOpaque = true
      background = JBColor.lazy { EditorColorsManager.getInstance().globalScheme.defaultBackground }
      border = JBUI.Borders.empty(SIDE_GAPS_M, SIDE_GAPS_L)
    }
  }

  private fun CoroutineScope.statusPanel(vm: GHPRCreateViewModel) =
    VerticalListPanel(STATUS_GAP).apply {
      add(createBranchesCheckState(vm))
      add(createProgressState(vm))
      makeVisibleIfAnyChildIsVisible()
    }

  private fun CoroutineScope.createBranchesCheckState(vm: GHPRCreateViewModel): JComponent =
    HorizontalListPanel(TEXT_LINK_GAP).apply {
      launchNow {
        vm.branchesCheckState.debounce(50).collect { computedResult ->
          removeAll()
          computedResult?.onInProgress {
            add(LoadingLabel(message("pull.request.create.checking.branches")))
            isVisible = true
          }?.onFailure {
            add(ErrorLabel(message("pull.request.create.failed.to.check.branches")))
            add(ErrorLink(it))
            add(RefreshIconLabelButton(vm))
            isVisible = true
          }?.onSuccess { result ->
            when (result) {
              is BranchesCheckResult.AlreadyExists -> {
                add(ErrorLabel(message("pull.request.create.already.exists")))
                add(ActionLink(message("pull.request.create.already.exists.view")) { result.open() })
                isVisible = true
              }
              is BranchesCheckResult.NoChanges -> {
                add(ErrorLabel(message("pull.request.create.no.changes",
                                       result.baseBranch.nameForRemoteOperations,
                                       result.headBranch.name)))
                isVisible = true
              }
              BranchesCheckResult.OK -> {
                isVisible = false
              }
            }
          } ?: run {
            isVisible = false
          }
          revalidate()
        }
      }
    }

  private fun CoroutineScope.createProgressState(vm: GHPRCreateViewModel): JComponent {
    return HorizontalListPanel(TEXT_LINK_GAP).apply {
      launchNow {
        vm.creationProgress.collectScoped {
          if (it == null || it == CreationState.CollectingData || it == CreationState.Created) {
            isVisible = false
            return@collectScoped
          }
          isVisible = true
          when (it) {
            CreationState.Pushing -> add(LoadingLabel(message("pull.request.create.pushing")))
            CreationState.CallingAPI -> add(LoadingLabel(message("pull.request.create.creating")))
            CreationState.SettingMetadata -> add(LoadingLabel(message("pull.request.create.setting.metadata")))
            is CreationState.Error -> {
              add(ErrorLabel(message("pull.request.create.error")))
              add(ErrorLink(it.error))
            }
            else -> Unit
          }
          revalidate()

          try {
            awaitCancellation()
          }
          finally {
            removeAll()
          }
        }
      }
    }
  }

  private fun CoroutineScope.actionsPanel(vm: GHPRCreateViewModel): JComponent {
    val cs = this
    val creationEnabledFlow = vm.branchesCheckState.combineState(vm.creationProgress) { check, progress ->
      check?.getOrNull() == BranchesCheckResult.OK && (progress == null || progress is CreationState.Error)
    }

    val createAction = swingAction(message("pull.request.create.action")) {
      vm.create(false)
    }.apply {
      isEnabled = false
      bindEnabledIn(cs, creationEnabledFlow)
    }
    val createDraftAction = swingAction(message("pull.request.create.draft.action")) {
      vm.create(true)
    }.apply {
      isEnabled = false
      bindEnabledIn(cs, creationEnabledFlow)
    }
    val createButton = JBOptionButton(createAction, arrayOf(createDraftAction)).apply {
      defaultButton()
    }

    return HorizontalListPanel(BUTTONS_GAP).apply {
      add(createButton)
    }
  }
}

private fun createCommitsPopupPresenter(commit: VcsCommitMetadata) = CommitPresentation(
  titleHtml = commit.subject,
  descriptionHtml = commit.fullMessage.split("\n\n").getOrNull(1).orEmpty(),
  author = VcsUserUtil.getShortPresentation(commit.author),
  committedDate = Date(commit.authorTime)
)

private fun createReviewersListPanelHandle(
  vm: LabeledListPanelViewModel<GHPullRequestRequestedReviewer>,
  avatarIconsProvider: GHAvatarIconsProvider,
): Pair<JComponent, JComponent> {
  val label = LabeledListComponentsFactory.createLabelPanel(
    vm.items.mapState { it.isEmpty() },
    message("pull.request.no.reviewers"),
    message("pull.request.reviewers")
  )

  val list = LabeledListComponentsFactory.createListPanel(
    vm.items,
    { comp, _ -> editList(comp, vm, GHUIUtil.SelectionPresenters.PRReviewers(avatarIconsProvider)) },
    { UserLabel(it, avatarIconsProvider) },
  )

  return label to list
}

private fun createAssigneesListPanelHandle(
  vm: LabeledListPanelViewModel<GHUser>,
  avatarIconsProvider: GHAvatarIconsProvider,
): Pair<JComponent, JComponent> {
  val label = LabeledListComponentsFactory.createLabelPanel(
    vm.items.mapState { it.isEmpty() },
    message("pull.request.unassigned"),
    message("pull.request.assignees"),
  )

  val list = LabeledListComponentsFactory.createListPanel(
    vm.items,
    { comp, _ -> editList(comp, vm, GHUIUtil.SelectionPresenters.Users(avatarIconsProvider)) },
    { UserLabel(it, avatarIconsProvider) },
  )

  return label to list
}

private fun createLabelsListPanelHandle(vm: LabeledListPanelViewModel<GHLabel>): Pair<JComponent, JComponent> {
  val label = LabeledListComponentsFactory.createLabelPanel(
    vm.items.mapState { it.isEmpty() },
    message("pull.request.no.labels"),
    message("pull.request.labels")
  )

  val list = LabeledListComponentsFactory.createListPanel(
    vm.items,
    { comp, _ -> editList(comp, vm, GHUIUtil.SelectionPresenters.Labels()) },
    { LabelLabel(it) },
  )

  return label to list
}

@Suppress("FunctionName")
private fun UserLabel(user: GHPullRequestRequestedReviewer, avatarIconsProvider: GHAvatarIconsProvider) =
  JLabel(user.shortName, avatarIconsProvider.getIcon(user.avatarUrl, Avatar.Sizes.BASE), SwingConstants.LEFT).apply {
    border = JBUI.Borders.empty(UIUtil.DEFAULT_VGAP, UIUtil.DEFAULT_HGAP / 2)
  }

@Suppress("FunctionName")
private fun LabelLabel(label: GHLabel) =
  Wrapper(GHUIUtil.createIssueLabelLabel(label)).apply {
    border = JBUI.Borders.empty(UIUtil.DEFAULT_VGAP + 1, UIUtil.DEFAULT_HGAP / 2, UIUtil.DEFAULT_VGAP + 2, UIUtil.DEFAULT_HGAP / 2)
  }

@Suppress("FunctionName")
private fun ErrorLabel(text: @Nls String) = JLabel(text, AllIcons.Ide.FatalError, SwingConstants.LEFT).also {
  JLabelUtil.setTrimOverflow(it, true)
}

private suspend fun <T : Any> editList(
  parentComponent: JComponent,
  vm: LabeledListPanelViewModel<T>,
  getItemPresentation: (T) -> PopupItemPresentation,
) {
  val newList = ChooserPopupUtil.showMultipleChooserPopupWithIncrementalLoading(
    RelativePoint.getNorthEastOf(parentComponent),
    vm.items.value,
    vm.getSelectableItemsState(),
    getItemPresentation,
    PopupConfig(showDirection = ShowDirection.ABOVE)
  )
  vm.adjustList(newList)
}

private fun <T : Any> LabeledListPanelViewModel<T>.getSelectableItemsState(): StateFlow<IncrementallyComputedValue<List<T>>> {
  val current = items.value
  return selectableItems.mapState { state ->
    val loaded = state.valueOrNull ?: return@mapState state
    val merged = current + loaded.filterNot(current::contains)
    val exception = state.exceptionOrNull

    when {
      exception != null -> IncrementallyComputedValue.partialFailure(merged, exception)
      state.isComplete -> IncrementallyComputedValue.success(merged)
      else -> IncrementallyComputedValue.partialSuccess(merged)
    }
  }
}

@Suppress("FunctionName")
private fun ErrorLink(error: Throwable) =
  ActionLink(message("pull.request.create.error.details")).also { link ->
    link.addActionListener {
      val errorStatusPresenter = ErrorStatusPresenter.simpleHTML(message("pull.request.create.error"),
                                                                 descriptionProvider = GHAPIExceptionUtil::getPresentableMessage)
      val errorTextPane = ErrorStatusPanelFactory.create(error, errorStatusPresenter, ErrorStatusPanelFactory.Alignment.LEFT).let {
        ScrollPaneFactory.createScrollPane(it, true)
      }.apply {
        preferredSize = JBDimension(300, 400)
      }
      JBPopupFactory.getInstance().createComponentPopupBuilder(errorTextPane, errorTextPane)
        .setResizable(true)
        .setCancelOnClickOutside(true)
        .createPopup().showAbove(link)
    }
  }

@Suppress("FunctionName")
private fun RefreshIconLabelButton(vm: GHPRCreateViewModel): IconLabelButton {
  return IconLabelButton(AllIcons.Actions.Refresh) {
    vm.refreshBranchesState()
  }.also {
    it.toolTipText = message("pull.request.create.error.refresh")
  }
}

@Suppress("FunctionName")
private fun HintPane(message: @Nls String) = SimpleHtmlPane(message).apply {
  foreground = UIUtil.getContextHelpForeground()
}

private fun JComponent.makeVisibleIfAnyChildIsVisible(): ContainerListener {
  fun updateVisibility() {
    isVisible = components.any { it.isVisible }
  }

  val visibilityListener = object : ComponentAdapter() {
    override fun componentShown(e: ComponentEvent) = updateVisibility()
    override fun componentHidden(e: ComponentEvent) = updateVisibility()
  }

  val listener = object : ContainerListener {
    override fun componentAdded(e: ContainerEvent) {
      e.component.addComponentListener(visibilityListener)
      updateVisibility()
    }

    override fun componentRemoved(e: ContainerEvent) {
      e.component.removeComponentListener(visibilityListener)
      updateVisibility()
    }
  }
  addContainerListener(listener)
  components.forEach {
    it.addComponentListener(visibilityListener)
  }
  updateVisibility()
  return listener
}
