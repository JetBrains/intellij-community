// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.CommonBundle
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.diff.statistics.RevertUsedOn
import com.intellij.diff.statistics.SideAppliedFrom
import com.intellij.diff.util.Side
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.changes.ui.ChangesComparator
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport
import com.intellij.openapi.vcs.changes.ui.NoneChangesGroupingFactory
import com.intellij.openapi.vcs.changes.ui.TreeModelBuilder
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
import com.intellij.ui.TableSpeedSearch
import com.intellij.ui.TableUtil
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.components.DslLabel
import com.intellij.ui.dsl.builder.components.DslLabelType
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.gridLayout.UnscaledGapsY
import com.intellij.ui.treeStructure.treetable.ListTreeTableModelOnColumns
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.util.EditSourceOnDoubleClickHandler
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.Convertor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.initOnShow
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayer
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.table.AbstractTableModel
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreeNode

/**
 * Shows the [state] of the conflicts, and sends each action of the user to a callback. It changes no state of the conflicts itself.
 */
internal class MultipleFileMergePanel(
  private val project: Project,
  private val state: StateFlow<MergeConflictsState>,
  mergeSession: MergeSession,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  private val rootPane: JRootPane,
  private val onClose: () -> Unit,
  private val onAcceptAndFinish: () -> Unit,
  acceptSideForSelection: (List<VirtualFile>, Side, SideAppliedFrom) -> Unit,
  private val revertResolution: (List<VirtualFile>) -> Unit,
  private val showMergeDialog: (List<VirtualFile>, FileOpenedFrom) -> Unit,
  private val resolveAutomatically: () -> Unit,
) {
  private val columns = createConflictsColumns(mergeDialogCustomizer, mergeSession)
  private val tableModel = ListTreeTableModelOnColumns(DefaultMutableTreeNode(), columns)

  val table: MergeConflictsTreeTable = MergeConflictsTreeTable(tableModel).apply {
    tree.addTreeSelectionListener { onSelectionChanged(this.selectedFiles) }
    preferredScrollableViewportSize = JBUI.size(600, 300)
    TableSpeedSearch.installOn(this, Convertor { (it as? VirtualFile)?.name })
  }

  /** The labels of the yours and the theirs columns. */
  val yoursAndTheirsLabels: Pair<String, String> = MergeUIUtil.getYoursAndTheirsLabels(columns.map { it.name })

  private var groupByDirectory: Boolean
    get() = VcsConfiguration.getInstance(project).GROUP_MULTIFILE_MERGE_BY_DIRECTORY
    set(value) {
      VcsConfiguration.getInstance(project).GROUP_MULTIFILE_MERGE_BY_DIRECTORY = value
    }

  /** Sorts the files as the table shows them. */
  val fileComparator: Comparator<VirtualFile> get() = ChangesComparator.getVirtualFileComparator(!groupByDirectory)

  private lateinit var descriptionLabel: JLabel
  private lateinit var resolveAutomaticallyButton: JButton
  private lateinit var resolveStatusLabel: ResolveStatusLabel
  private lateinit var reviewOrResolveButton: JButton
  private lateinit var acceptAndFinishButton: JButton
  private var resolveActionControllers: List<MergeResolveActionComponentController> = emptyList()
  private var selectedFiles: List<VirtualFile> = emptyList()
  /** True when the user did another action after Resolve All Simple Conflicts. The panel then hides the result until the next run. */
  private var isAutoResolveStatusHidden = false
  private val animatedIcon = AnimatedIcon.Default()

  /** The structure of the tree that the table shows, or null before the first build. */
  private var treeStructure: TreeStructure? = null

  @Nls
  private var currentDescription: String = VcsBundle.message("merge.loading.merge.details")

  private val acceptSideForSelection: (List<VirtualFile>, Side, SideAppliedFrom) -> Unit = { files, side, from ->
    acceptSideForSelection(files, side, from)
    hideAutoResolveStatus()
  }

  val centerComponent: JComponent = createCenterPanel()
  val southComponent: JComponent = createSouthPanel()

  init {
    rebuildTree(createTreeStructure(state.value), SetDefaultTreeStateStrategy())
  }

  private fun createCenterPanel(): JComponent {
    object : DoubleClickListener() {
      override fun onDoubleClick(event: MouseEvent): Boolean {
        if (EditSourceOnDoubleClickHandler.isToggleEvent(table.tree, event)) return false
        openSelectionInMergeViewer(FileOpenedFrom.ROW_CLICK)
        return false
      }
    }.installOn(table)
    table.installConflictsRenderers(project = project,
                                    getFileState = { state.value[it] },
                                    showFlatten = { !groupByDirectory },
                                    getSelectedFiles = { selectedFiles },
                                    onAcceptButtonClick = { _, column ->
                                      val side = when (column) {
                                        1 -> Side.LEFT
                                        2 -> Side.RIGHT
                                        else -> error("Invalid column index: $column")
                                      }
                                      acceptSideForSelection(selectedFiles, side, SideAppliedFrom.BUTTON)
                                    })
    table.installTableContextMenu()
    val defaultSpacingConfiguration = IntelliJSpacingConfiguration()
    val mergeContext = MergeResolveActionContext(
      project = project,
      selectionHintFilesProvider = { selectedFiles },
      closeSourceUiHandler = onAcceptAndFinish,
    )
    resolveActionControllers = createMergeResolveActionComponentControllers(mergeContext, ITERATIVE_MERGE_DIALOG_ACTION_PLACE)
    return panel {
      row {
        descriptionLabel = label(currentDescription).component.apply {
          initOnShow("MultipleFileMergeDialog - Load Label") {
            @Suppress("HardCodedStringLiteral") // withContext loses the nls annotation
            currentDescription = withContext(Dispatchers.Default) {
              mergeDialogCustomizer.getMultipleFileMergeDescription(state.value.files.map { it.file })
            }.also {
              text = it
            }
          }
        }
      }.customize(UnscaledGapsY(top = 8, bottom = 4))
      row {
        resolveActionControllers.forEach { controller ->
          cell(controller.component)
            .customize(UnscaledGaps(right = defaultSpacingConfiguration.segmentedButtonHorizontalGap))
        }

        // The status cell sets the gap to the right. Keep the default vertical gaps, so the row keeps its height.
        val verticalGap = defaultSpacingConfiguration.verticalComponentGap
        resolveAutomaticallyButton =
          button(VcsBundle.message("multiple.file.iterative.merge.resolve.automatically"),
                 actionListener = { onResolveAutomaticallyClick() }).applyToComponent {
            icon = AllIcons.Diff.MagicResolve
          }.customize(UnscaledGaps(top = verticalGap, bottom = verticalGap)).component

        resolveStatusLabel = cell(ResolveStatusLabel())
          .align(Align.FILL)
          .resizableColumn()
          .customize(UnscaledGaps(left = defaultSpacingConfiguration.segmentedButtonHorizontalGap,
                                  right = defaultSpacingConfiguration.horizontalSmallGap))
          .component
        cell(createViewOptionsToolbar().component)
          .align(AlignX.RIGHT)
      }

      row {
        scrollCell(JLayer(table, DisabledStateLayerUI(table)))
          .align(Align.FILL)
      }.resizableRow()
    }.apply {
      // If the width is smaller than this, then buttons don't render properly
      minimumSize = JBUI.size(710, 240)

      preferredSize = JBUI.size(890, if (state.value.files.size <= 6) 400 else 500)

      launchOnShow("MultipleFileMergePanel") {
        renderStateChanges()
      }
    }
  }

  private fun createSouthPanel(): JComponent = panel {
    val defaultSpacingConfiguration = IntelliJSpacingConfiguration()
    row {
      cell(JPanel()).resizableColumn()
      val closeAction = object : AbstractAction(CommonBundle.getCloseButtonText()) {
        override fun actionPerformed(e: ActionEvent) {
          onClose()
        }
      }
      cell(DialogWrapper.createJButtonForAction(closeAction, rootPane))
        .customize(UnscaledGaps(left = defaultSpacingConfiguration.segmentedButtonHorizontalGap))

      val acceptAndFinishAction = object : AbstractAction(VcsBundle.message("multiple.file.iterative.merge.accept.finish")) {
        override fun actionPerformed(e: ActionEvent) {
          val allReviewed = state.value.areUnprocessedFilesResolvedAndReviewed
          MergeStatisticsCollector.logDialogAccept(project, allReviewed)
          onAcceptAndFinish()
        }
      }
      acceptAndFinishButton = DialogWrapper.createJButtonForAction(acceptAndFinishAction, rootPane)
      cell(acceptAndFinishButton)
        .customize(UnscaledGaps(left = defaultSpacingConfiguration.segmentedButtonHorizontalGap))

      val reviewOrResolveAction = object : AbstractAction(VcsBundle.message("multiple.file.iterative.merge.resolve.manually")) {
        override fun actionPerformed(e: ActionEvent) {
          openSelectionInMergeViewer(FileOpenedFrom.RESOLVE_BUTTON)
        }
      }
      reviewOrResolveButton = DialogWrapper.createJButtonForAction(reviewOrResolveAction, rootPane)
      cell(reviewOrResolveButton)
        .customize(UnscaledGaps(left = defaultSpacingConfiguration.segmentedButtonHorizontalGap))
    }.customize(UnscaledGapsY(top = 32))
  }

  private fun createViewOptionsToolbar(): ActionToolbar {
    val viewOptionsGroup = DefaultActionGroup(IdeBundle.message("group.view.options"), true).apply {
      templatePresentation.icon = AllIcons.Actions.Show
      add(object : DumbAwareToggleAction(VcsBundle.messagePointer("multiple.file.merge.group.by.directory.checkbox"),
                                         VcsBundle.messagePointer("multiple.file.merge.group.by.directory.checkbox"),
                                         AllIcons.Actions.ToggleVisibility) {

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = groupByDirectory

        override fun setSelected(e: AnActionEvent, state: Boolean) {
          toggleGroupByDirectory(state)
        }
      })
    }

    val toolbarGroup = DefaultActionGroup().apply { add(viewOptionsGroup) }
    return ActionManager.getInstance()
      .createActionToolbar(ActionPlaces.TOOLBAR, toolbarGroup, true)
      .apply {
        setTargetComponent(table)
      }
  }

  @RequiresEdt
  fun onSelectionChanged(selectedFiles: List<VirtualFile>) {
    this.selectedFiles = selectedFiles
    render(state.value)
  }

  /**
   * Renders each state of the conflicts. It renders also during a modal progress of the dialog, so that the panel shows the run of
   * Resolve All Simple Conflicts.
   */
  @VisibleForTesting
  suspend fun renderStateChanges() {
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      state.collect { render(it) }
    }
  }

  @RequiresEdt
  private fun render(state: MergeConflictsState) {
    val structure = createTreeStructure(state)
    if (structure != treeStructure) {
      rebuildTree(structure, OnModelChangeTreeStateStrategy())
    }

    (val unmergeableFileSelected, val allSelectedFilesResolved) = state.getSelectionState(selectedFiles)
    val autoResolve = state.autoResolve
    val isResolvingConflicts = when (autoResolve) {
      AutoResolveState.Running -> true
      AutoResolveState.NotStarted, is AutoResolveState.Finished -> false
    }
    val autoResolvableFiles = state.files.any { it.changes?.hasAutoResolvableChanges == true }
    val allFilesResolved = state.files.all { it.changes?.unresolved == 0 }
    resolveAutomaticallyButton.apply {
      // Initially enable the button regardless of resolvable changes
      isEnabled = when {
        autoResolvableFiles -> true
        allFilesResolved -> false
        else -> when (autoResolve) {
          AutoResolveState.NotStarted -> true
          AutoResolveState.Running -> false
          is AutoResolveState.Finished -> autoResolve.canRunAgain
        }
      }
      icon = if (isResolvingConflicts) animatedIcon else AllIcons.Diff.MagicResolve
      disabledIcon = if (isResolvingConflicts) animatedIcon else IconLoader.getDisabledIcon(AllIcons.Diff.MagicResolve)
      text = if (isResolvingConflicts) VcsBundle.message("multiple.file.merge.dialog.progress.title.resolving.conflicts")
      else VcsBundle.message("multiple.file.iterative.merge.resolve.automatically")

      toolTipText = when {
        isResolvingConflicts -> null
        !isEnabled -> VcsBundle.message("multiple.file.iterative.merge.resolve.automatically.disabled.tooltip")
        else -> VcsBundle.message("multiple.file.iterative.merge.resolve.automatically.tooltip")
      }
    }

    table.isEnabled = !isResolvingConflicts
    resolveStatusLabel.text = when (autoResolve) {
      AutoResolveState.NotStarted, AutoResolveState.Running -> ""
      is AutoResolveState.Finished -> if (isAutoResolveStatusHidden) "" else autoResolve.getStatusText()
    }

    reviewOrResolveButton.apply {
      isEnabled = table.isEnabled && !unmergeableFileSelected
      text = if (allSelectedFilesResolved) VcsBundle.message("multiple.file.iterative.merge.review.changes")
      else VcsBundle.message("multiple.file.iterative.merge.resolve.manually")
    }

    acceptAndFinishButton.isEnabled = table.isEnabled && state.areUnprocessedFilesResolved

    if (state.areUnprocessedFilesResolvedAndReviewed) {
      reviewOrResolveButton.isVisible = false
      rootPane.defaultButton = acceptAndFinishButton
      descriptionLabel.text = VcsBundle.message("multiple.file.iterative.merge.all.reviews.resolved")
      descriptionLabel.icon = AllIcons.Status.Success
    }
    else {
      reviewOrResolveButton.isVisible = true
      rootPane.defaultButton = reviewOrResolveButton
      descriptionLabel.text = currentDescription
      descriptionLabel.icon = null
    }

    table.repaint()
    resolveActionControllers.forEach { it.update() }
  }

  private fun createTreeStructure(state: MergeConflictsState): TreeStructure {
    val [resolvedFiles, unresolvedFiles] = state.unprocessedFiles.partition { it.isResolved }
    return TreeStructure(unresolvedFiles = unresolvedFiles.map { it.file },
                         resolvedFiles = resolvedFiles.map { it.file },
                         showResolvedGroup = resolvedFiles.isNotEmpty() || state.autoResolve.hasStarted,
                         groupByDirectory = groupByDirectory)
  }

  /**
   * Builds the tree of the table again. The selection listener renders the panel when the [strategy] changes the selection.
   */
  private fun <State> rebuildTree(structure: TreeStructure, strategy: TreeTableStateStrategy<State>) {
    treeStructure = structure
    val grouping = when {
      structure.groupByDirectory -> ChangesGroupingSupport.findFactory(ChangesGroupingSupport.DIRECTORY_GROUPING) ?: NoneChangesGroupingFactory
      else -> NoneChangesGroupingFactory
    }
    val unresolvedNode = ConflictsGroupNode(ConflictsNodeType.UNRESOLVED)
    val resolvedNode = ConflictsGroupNode(ConflictsNodeType.RESOLVED)
    val treeModel = TreeModelBuilder(project, grouping).apply {
      if (structure.unresolvedFiles.isNotEmpty()) {
        insertSubtreeRoot(unresolvedNode)
        insertFilesIntoNode(structure.unresolvedFiles, unresolvedNode)
      }
      if (structure.showResolvedGroup) {
        insertSubtreeRoot(resolvedNode)
        insertFilesIntoNode(structure.resolvedFiles, resolvedNode)
      }
    }.build()

    val savedState = strategy.saveState(table)
    tableModel.setRoot(treeModel.root as TreeNode)
    strategy.restoreState(table, savedState)
    (table.model as? AbstractTableModel)?.fireTableDataChanged()
    TableUtil.scrollSelectionToVisible(table)
  }

  private fun toggleGroupByDirectory(isGrouped: Boolean) {
    if (groupByDirectory == isGrouped) return
    groupByDirectory = isGrouped
    rebuildTree(createTreeStructure(state.value), OnGroupingChangeTreeStateStrategy())
  }

  /**
   * Returns false when the user keeps the dialog open. The dialog calls it for each close by Close, Esc, or the window close button.
   */
  fun confirmClose(): Boolean {
    return !state.value.hasPartiallyResolvedFiles ||
           MessageDialogBuilder.yesNo(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.title"),
                                      VcsBundle.message("multiple.file.iterative.merge.close.confirmation.message"))
             .yesText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.yes"))
             .noText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.no"))
             .ask(project)
  }

  private fun TreeTable.installTableContextMenu() {
    val group = DefaultActionGroup().apply {
      val [yoursLabel, theirsLabel] = yoursAndTheirsLabels
      add(object : DumbAwareAction(VcsBundle.message("multiple.file.iterative.merge.accept", yoursLabel)) {
        override fun actionPerformed(e: AnActionEvent) {
          acceptSideForSelection(selectedFiles, Side.LEFT, SideAppliedFrom.CONTEXT_MENU)
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          val selection = state.value.getSelectionState(selectedFiles)
          e.presentation.isEnabled = !selection.unacceptableFileSelected && !selection.resolvedFilesSelected
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
      })
      add(object : DumbAwareAction(VcsBundle.message("multiple.file.iterative.merge.accept", theirsLabel)) {
        override fun actionPerformed(e: AnActionEvent) {
          acceptSideForSelection(selectedFiles, Side.RIGHT, SideAppliedFrom.CONTEXT_MENU)
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          val selection = state.value.getSelectionState(selectedFiles)
          e.presentation.isEnabled = !selection.unacceptableFileSelected && !selection.resolvedFilesSelected
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
      })
      addSeparator()
      add(object : DumbAwareAction(VcsBundle.message("multiple.file.iterative.merge.revert.resolution"),
                                   VcsBundle.message("multiple.file.iterative.merge.revert.resolution"),
                                   AllIcons.Actions.Rollback) {
        override fun actionPerformed(e: AnActionEvent) {
          val confirmed = MessageDialogBuilder
            .yesNo(VcsBundle.message("multiple.file.iterative.merge.revert.confirmation.title"),
                   VcsBundle.message("multiple.file.iterative.merge.revert.confirmation.message", selectedFiles.size))
            .yesText(CommonBundle.message("button.revert"))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getQuestionIcon())
            .ask(project)
          if (confirmed) {
            val selected = selectedFiles
            val current = state.value
            val anyResolved = selected.any { current[it]?.isResolved == true }
            val anyUnresolved = selected.any { current[it]?.isResolved != true }
            val usedOn = when {
              anyResolved && anyUnresolved -> RevertUsedOn.BOTH
              anyResolved -> RevertUsedOn.RESOLVED
              else -> RevertUsedOn.UNRESOLVED
            }
            MergeStatisticsCollector.logRevertUsedOnTable(project, selected.size, usedOn)
            hideAutoResolveStatus()
            revertResolution(selected)
          }
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          e.presentation.isEnabled = state.value.getSelectionState(selectedFiles).onlyRevertableFilesSelected
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
      })
    }
    PopupHandler.installPopupMenu(this, group, ActionPlaces.POPUP)
  }

  /**
   * Opens the selected files in the merge viewer, then the other files to resolve or to review.
   * A selected file that cannot be merged by its content opens nothing.
   */
  private fun openSelectionInMergeViewer(from: FileOpenedFrom) {
    if (state.value.getSelectionState(selectedFiles).unmergeableFileSelected) return
    hideAutoResolveStatus()
    showMergeDialog(selectedFiles, from)
  }

  private fun hideAutoResolveStatus() {
    isAutoResolveStatusHidden = true
    render(state.value)
  }

  private fun onResolveAutomaticallyClick() {
    isAutoResolveStatusHidden = false
    resolveAutomatically()
    // Select the first file again, as the files moved between the groups
    rebuildTree(createTreeStructure(state.value), SetDefaultTreeStateStrategy())
    render(state.value)
  }
}

/**
 * The files and the groups of the tree of the table. The panel builds the tree again only when they change.
 */
private data class TreeStructure(
  val unresolvedFiles: List<VirtualFile>,
  val resolvedFiles: List<VirtualFile>,
  val showResolvedGroup: Boolean,
  val groupByDirectory: Boolean,
)

private fun AutoResolveState.Finished.getStatusText(): @Nls String = when {
  resolvedChanges == 0 -> VcsBundle.message("multiple.file.iterative.merge.status.none.resolved")
  unresolvedChanges == 0 -> VcsBundle.message("multiple.file.iterative.merge.status.all.resolved")
  else -> VcsBundle.message("multiple.file.iterative.merge.status.partially.resolved", resolvedChanges, unresolvedChanges,
                            filesWithUnresolvedChanges)
}

/**
 * What the panel needs to know about the selected files.
 */
private data class SelectionState(
  val unmergeableFileSelected: Boolean,
  val unacceptableFileSelected: Boolean,
  val resolvedFilesSelected: Boolean,
  val onlyRevertableFilesSelected: Boolean,
  val allSelectedFilesResolved: Boolean,
)

private fun MergeConflictsState.getSelectionState(selectedFiles: List<VirtualFile>): SelectionState {
  val selected = selectedFiles.mapNotNull { this[it] }
  return SelectionState(
    unmergeableFileSelected = selected.any { !it.canMerge },
    unacceptableFileSelected = selected.any { !it.canAcceptRevision },
    resolvedFilesSelected = selected.any { it.isResolved },
    onlyRevertableFilesSelected = selectedFiles.isNotEmpty() && selected.size == selectedFiles.size &&
                                  selected.all { (it.changes?.resolved ?: 0) > 0 },
    allSelectedFilesResolved = selected.all { it.isResolved },
  )
}

private class ResolveStatusLabel : JPanel(null) {
  private val textPane = DslLabel(DslLabelType.LABEL).apply {
    maxLineLength = MAX_LINE_LENGTH_WORD_WRAP
  }

  var text: @Nls String = ""
    set(value) {
      if (field == value) return
      field = value
      textPane.text = value
      revalidate()
      repaint()
    }

  init {
    isOpaque = false
    add(textPane)
    putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps(top = 4, bottom = 4))
  }

  override fun doLayout() {
    val textHeight = getTextHeight()
    textPane.setBounds(0, (height - textHeight) / 2, width, textHeight)
  }

  private fun getTextHeight(): Int {
    // The text pane wraps the text to its current width when it calculates the preferred height
    textPane.setSize(width, textPane.height.coerceAtLeast(1))
    return textPane.preferredSize.height
  }
}