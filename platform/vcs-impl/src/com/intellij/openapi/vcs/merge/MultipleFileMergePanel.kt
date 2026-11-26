// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.CommonBundle
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.MagicWandResult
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
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingPolicyFactory
import com.intellij.openapi.vcs.changes.ui.TreeModelBuilder
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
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
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.util.EditSourceOnDoubleClickHandler
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.initOnShow
import kotlinx.coroutines.Dispatchers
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
import javax.swing.tree.DefaultTreeModel

internal class MultipleFileMergePanel(
  private val project: Project,
  private val dialogModel: MultipleFileMergeModel,
  private val table: MergeConflictsTreeTable,
  private val columnNames: List<String>,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  private val rootPane: JRootPane,
  private val onClose: () -> Unit,
  private val onAcceptAndFinish: () -> Unit,
  acceptSideForSelection: (Side, SideAppliedFrom) -> Unit,
  private val showMergeDialog: (FileOpenedFrom) -> Unit,
  private val toggleGroupByDirectory: (Boolean) -> Unit,
  private val resolveAutomatically: () -> Unit,
  private val getGroupByDirectory: () -> Boolean,
  private val updateTable: () -> Unit,
) {

  private lateinit var descriptionLabel: JLabel
  private lateinit var resolveAutomaticallyButton: JButton
  private lateinit var resolveStatusLabel: ResolveStatusLabel
  private lateinit var reviewOrResolveButton: JButton
  private lateinit var acceptAndFinishButton: JButton
  private var resolveActionControllers: List<MergeResolveActionComponentController> = emptyList()
  private var wasResolveAutomaticallyPressedOnce = false
  private var isResolveAutomaticallyPressed = false
  private var isResolvingConflicts = false

  @Nls
  private var currentDescription: String = VcsBundle.message("merge.loading.merge.details")

  private val acceptSideForSelection: (Side, SideAppliedFrom) -> Unit = { side, from ->
    acceptSideForSelection(side, from)
    clearAutoResolveStatus()
  }

  fun createCenterPanel(): JComponent {
    object : DoubleClickListener() {
      override fun onDoubleClick(event: MouseEvent): Boolean {
        if (EditSourceOnDoubleClickHandler.isToggleEvent(table.tree, event)) return false
        openSelectionInMergeViewer(FileOpenedFrom.ROW_CLICK)
        return false
      }
    }.installOn(table)
    table.installConflictsRenderers(project = project,
                                    dataHolder = dialogModel.dataHolder,
                                    showFlatten = { !getGroupByDirectory() },
                                    getSelectedFiles = { state.selectedFiles },
                                    onAcceptButtonClick = { _, column ->
                                      val side = when (column) {
                                        1 -> Side.LEFT
                                        2 -> Side.RIGHT
                                        else -> error("Invalid column index: $column")
                                      }
                                      acceptSideForSelection(side, SideAppliedFrom.BUTTON)
                                    })
    table.installTableContextMenu()
    val defaultSpacingConfiguration = IntelliJSpacingConfiguration()
    val mergeContext = MergeResolveActionContext(
      project = project,
      selectionHintFilesProvider = { if (::state.isInitialized) state.selectedFiles else emptyList() },
      closeSourceUiHandler = onAcceptAndFinish,
    )
    resolveActionControllers = createMergeResolveActionComponentControllers(mergeContext, ITERATIVE_MERGE_DIALOG_ACTION_PLACE)
    return panel {
      row {
        descriptionLabel = label(currentDescription).component.apply {
          initOnShow("MultipleFileMergeDialog - Load Label") {
            @Suppress("HardCodedStringLiteral") // withContext loses the nls annotation
            currentDescription = withContext(Dispatchers.Default) {
              mergeDialogCustomizer.getMultipleFileMergeDescription(dialogModel.files)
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
          button(VcsBundle.message(if (isResolvingConflicts) "multiple.file.merge.dialog.progress.title.resolving.conflicts"
                                   else "multiple.file.iterative.merge.resolve.automatically"),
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

      preferredSize = JBUI.size(890, if (dialogModel.files.size <= 6) 400 else 500)
    }
  }

  fun createSouthPanel(): JComponent = panel {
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
          val allReviewed = ::state.isInitialized && state.allFilesResolvedAndReviewed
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

        override fun isSelected(e: AnActionEvent): Boolean = getGroupByDirectory()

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

  private lateinit var state: IterativeMergeDialogState
  fun onTreeChanged(selectedFiles: List<VirtualFile>) {
    val iterativeFiles = dialogModel.unprocessedFiles.toList()
    state = IterativeMergeDialogState(
      selectedFiles = selectedFiles,
      filesThatShouldBeResolvedIteratively = iterativeFiles,
      unmergeableFileSelected = selectedFiles.any { !dialogModel.mergeSession.canMerge(it) },
      unacceptableFileSelected = selectedFiles.any { !dialogModel.mergeSession.canAcceptRevision(it) },
      resolvedFilesSelected = selectedFiles.any { dialogModel.dataHolder.isFileResolved(it) },
      allSelectedFilesResolved = selectedFiles.all { dialogModel.dataHolder.isFileResolved(it) },
      onlyRevertableFilesSelected = selectedFiles.isNotEmpty() && selectedFiles.all {
        dialogModel.dataHolder.getMergeConflictModel(it)?.getResolvedChanges()?.isNotEmpty() == true
      },
      allFilesResolvedAndReviewed = iterativeFiles.all {
        val mergeModel = dialogModel.dataHolder.getMergeConflictModel(it)
        mergeModel?.wasReviewed == true && mergeModel.getUnresolvedChanges().isEmpty()
      })
    updateButtonsState()
    resolveActionControllers.forEach { it.update() }
  }

  private val animatedIcon = AnimatedIcon.Default()
  private fun updateButtonsState() {
    val autoResolvableFiles =
      dialogModel.files.any { dialogModel.dataHolder.getMergeConflictModel(it)?.getAutoResolvableChanges()?.isNotEmpty() == true }
    val allFilesResolved =
      dialogModel.files.all { dialogModel.dataHolder.getMergeConflictModel(it)?.getUnresolvedChanges()?.isEmpty() == true }
    resolveAutomaticallyButton.apply {
      // Initially enable the button regardless of resolvable changes
      isEnabled = when {
        autoResolvableFiles -> true
        allFilesResolved -> false
        !wasResolveAutomaticallyPressedOnce -> true
        isResolveAutomaticallyPressed -> false
        isResolvingConflicts -> false
        else -> true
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

    reviewOrResolveButton.apply {
      isEnabled = table.isEnabled && !state.unmergeableFileSelected
      text = if (state.allSelectedFilesResolved) VcsBundle.message("multiple.file.iterative.merge.review.changes")
      else VcsBundle.message("multiple.file.iterative.merge.resolve.manually")
    }

    acceptAndFinishButton.isEnabled =
      table.isEnabled && state.filesThatShouldBeResolvedIteratively.all { dialogModel.dataHolder.isFileResolved(it) }

    if (state.allFilesResolvedAndReviewed) {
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
  }

  fun buildTreeModel(
    grouping: ChangesGroupingPolicyFactory,
    unresolvedFiles: List<VirtualFile>,
  ): DefaultTreeModel {
    val resolvedFiles = dialogModel.getResolvedFiles()
    val unresolvedFiles = unresolvedFiles - resolvedFiles
    val unresolvedNode = ConflictsGroupNode(ConflictsNodeType.UNRESOLVED)
    val resolvedNode = ConflictsGroupNode(ConflictsNodeType.RESOLVED)

    return TreeModelBuilder(project, grouping).apply {
      if (unresolvedFiles.isNotEmpty()) {
        insertSubtreeRoot(unresolvedNode)
        insertFilesIntoNode(unresolvedFiles, unresolvedNode)
      }
      if (resolvedFiles.isNotEmpty() || wasResolveAutomaticallyPressedOnce) {
        insertSubtreeRoot(resolvedNode)
        insertFilesIntoNode(resolvedFiles, resolvedNode)
      }
    }.build()
  }

  /**
   * Returns false when the user keeps the dialog open. The dialog calls it for each close by Close, Esc, or the window close button.
   */
  fun confirmClose(): Boolean {
    val hasPartiallyResolvedFiles = dialogModel.files.any {
      val mergeModel = dialogModel.dataHolder.getMergeConflictModel(it) ?: return@any false
      mergeModel.getResolvedChanges().isNotEmpty() && mergeModel.getUnresolvedChanges().isNotEmpty()
    }
    return !hasPartiallyResolvedFiles ||
           MessageDialogBuilder.yesNo(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.title"),
                                      VcsBundle.message("multiple.file.iterative.merge.close.confirmation.message"))
             .yesText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.yes"))
             .noText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.no"))
             .ask(project)
  }

  private fun TreeTable.installTableContextMenu() {
    val group = DefaultActionGroup().apply {
      val [yoursLabel, theirsLabel] = MergeUIUtil.getYoursAndTheirsLabels(columnNames)
      add(object : DumbAwareAction(VcsBundle.message("multiple.file.iterative.merge.accept", yoursLabel)) {
        override fun actionPerformed(e: AnActionEvent) {
          acceptSideForSelection(Side.LEFT, SideAppliedFrom.CONTEXT_MENU)
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          e.presentation.isEnabled = !state.unacceptableFileSelected && !state.resolvedFilesSelected
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
      })
      add(object : DumbAwareAction(VcsBundle.message("multiple.file.iterative.merge.accept", theirsLabel)) {
        override fun actionPerformed(e: AnActionEvent) {
          acceptSideForSelection(Side.RIGHT, SideAppliedFrom.CONTEXT_MENU)
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          e.presentation.isEnabled = !state.unacceptableFileSelected && !state.resolvedFilesSelected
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
                   VcsBundle.message("multiple.file.iterative.merge.revert.confirmation.message", state.selectedFiles.size))
            .yesText(CommonBundle.message("button.revert"))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getQuestionIcon())
            .ask(project)
          if (confirmed) {
            val selected = state.selectedFiles
            val anyResolved = selected.any { dialogModel.dataHolder.isFileResolved(it) }
            val anyUnresolved = selected.any { !dialogModel.dataHolder.isFileResolved(it) }
            val usedOn = when {
              anyResolved && anyUnresolved -> RevertUsedOn.BOTH
              anyResolved -> RevertUsedOn.RESOLVED
              else -> RevertUsedOn.UNRESOLVED
            }
            MergeStatisticsCollector.logRevertUsedOnTable(project, selected.size, usedOn)
            clearAutoResolveStatus()
            dialogModel.revertResolution(selected)
            isResolveAutomaticallyPressed = false
            updateTable()
          }
        }

        override fun update(e: AnActionEvent) {
          super.update(e)
          e.presentation.isEnabled = state.onlyRevertableFilesSelected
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
    if (state.unmergeableFileSelected) return
    clearAutoResolveStatus()
    showMergeDialog(from)
  }

  private fun clearAutoResolveStatus() {
    resolveStatusLabel.text = ""
  }

  private fun onResolveAutomaticallyClick() {
    wasResolveAutomaticallyPressedOnce = true
    isResolveAutomaticallyPressed = true
    isResolvingConflicts = true
    clearAutoResolveStatus()
    updateButtonsState()

    val resolvedBeforePerFile = dialogModel.files.associateWith { dialogModel.getResolvedChangeCount(it) }
    val resolvedConflictsBeforePerFile = dialogModel.files.associateWith { dialogModel.getResolvedConflictCount(it) }
    val resolvedBefore = resolvedBeforePerFile.values.sum()
    try {
      resolveAutomatically()
    }
    catch (e: ProcessCanceledException) {
      isResolveAutomaticallyPressed = false
      throw e
    }
    finally {
      isResolvingConflicts = false

      // Report the Magic Wand's effect per file so the distribution of outcomes can be counted,
      // plus one session event carrying the best result of this button press.
      var bestOfPress: MagicWandResult? = null
      for (file in dialogModel.files) {
        val fileResult = computeMagicWandResult(
          resolvedByAutoResolve = dialogModel.getResolvedChangeCount(file) - (resolvedBeforePerFile[file] ?: 0),
          unresolvedAfter = dialogModel.getUnresolvedChangeCount(file),
          newlyResolvedConflicts = dialogModel.getResolvedConflictCount(file) - (resolvedConflictsBeforePerFile[file] ?: 0),
        )
        MergeStatisticsCollector.logMagicWandPressed(project, fileResult)
        bestOfPress = bestMagicWandResultOf(bestOfPress, fileResult)
      }
      bestOfPress?.let { MergeStatisticsCollector.logMagicWandSession(project, it) }

      val resolvedByAutoResolve = countResolvedChanges() - resolvedBefore
      val totalUnresolved = countUnresolvedChanges()
      val filesWithUnresolved = dialogModel.files.count { dialogModel.getUnresolvedChangeCount(it) > 0 }

      resolveStatusLabel.text = when {
        resolvedByAutoResolve == 0 -> VcsBundle.message("multiple.file.iterative.merge.status.none.resolved")
        totalUnresolved == 0 -> VcsBundle.message("multiple.file.iterative.merge.status.all.resolved")
        else -> VcsBundle.message("multiple.file.iterative.merge.status.partially.resolved",
                                  resolvedByAutoResolve,
                                  totalUnresolved,
                                  filesWithUnresolved)
      }
      updateButtonsState()
    }
  }

  private fun countResolvedChanges(): Int = dialogModel.files.sumOf { dialogModel.getResolvedChangeCount(it) }

  private fun countUnresolvedChanges(): Int = dialogModel.files.sumOf { dialogModel.getUnresolvedChangeCount(it) }
}

/**
 * Classifies the Magic Wand's effect on a single file, from best to worst outcome:
 * the file is now fully resolved > a real (two-side) conflict was partially resolved >
 * only non-conflicting one-side changes were applied > nothing changed.
 */
@VisibleForTesting
internal fun computeMagicWandResult(
  resolvedByAutoResolve: Int,
  unresolvedAfter: Int,
  newlyResolvedConflicts: Int,
): MagicWandResult = when {
  resolvedByAutoResolve <= 0 -> MagicWandResult.NO_EFFECT
  unresolvedAfter == 0 -> MagicWandResult.FULLY_RESOLVED
  newlyResolvedConflicts > 0 -> MagicWandResult.PARTIALLY_RESOLVED
  else -> MagicWandResult.ONLY_SIDES_APPLIED
}

/** Picks the better (lower-ordinal) of two results; enum is declared best-to-worst. */
@VisibleForTesting
internal fun bestMagicWandResultOf(current: MagicWandResult?, candidate: MagicWandResult): MagicWandResult =
  if (current == null || candidate.ordinal < current.ordinal) candidate else current

private data class IterativeMergeDialogState(
  val selectedFiles: List<VirtualFile>,
  // The unprocessed files may include files that are binary or using external tools for resolving.
  // Those files will not trigger an iterative merge and will not have a model.
  val filesThatShouldBeResolvedIteratively: List<VirtualFile>,
  val unmergeableFileSelected: Boolean,
  val unacceptableFileSelected: Boolean,
  val resolvedFilesSelected: Boolean,
  val onlyRevertableFilesSelected: Boolean,
  val allSelectedFilesResolved: Boolean,
  val allFilesResolvedAndReviewed: Boolean,
)

private class ResolveStatusLabel : JPanel(null) {
  private val textPane = DslLabel(DslLabelType.LABEL).apply {
    maxLineLength = MAX_LINE_LENGTH_WORD_WRAP
  }

  var text: @Nls String = ""
    set(value) {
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