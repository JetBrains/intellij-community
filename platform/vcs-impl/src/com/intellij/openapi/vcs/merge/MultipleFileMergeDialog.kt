// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.CommonBundle
import com.intellij.configurationStore.StoreReloadManager
import com.intellij.diff.InvalidDiffRequestException
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.FileOpenedHow
import com.intellij.diff.statistics.MergeSide
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.diff.statistics.SideAppliedFrom
import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diff.DiffBundle
import com.intellij.openapi.editor.ReadOnlyModificationException
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.io.FileTooBigException
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls
import java.awt.event.ComponentAdapter
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.SwingUtilities

open class MultipleFileMergeDialog(
  private val project: Project,
  files: List<VirtualFile>,
  mergeProvider: MergeProvider,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
) : DialogWrapper(project) {
  private val model = MultipleFileMergeModel(project, files, mergeProvider, mergeDialogCustomizer, disposable)
  /** The files that the dialog resolved, in the order of the dialog. */
  val processedFiles: List<VirtualFile> get() = model.state.value.processedFiles

  private var popupCloseListener: ComponentAdapter? = null

  private val mergeViewerLauncher = MergeViewerLauncher(project, model)

  private val mergePanel = MultipleFileMergePanel(
    project = project,
    state = model.state,
    columns = createConflictsColumns(mergeDialogCustomizer, model.mergeSession),
    mergeDialogCustomizer = mergeDialogCustomizer,
    rootPane = rootPane,
    onClose = ::doCancelAction,
    onAcceptAndFinish = ::onAcceptAndFinishClick,
    closeSourceUi = ::acceptAndFinish,
    acceptSideForSelection = ::acceptSideForSelection,
    revertResolution = ::revertResolution,
    showMergeDialog = ::showMergeDialog,
    resolveAutomatically = ::resolveAutomatically,
  )

  init {
    StoreReloadManager.getInstance(project).blockReloadingProjectOnExternalChanges()
    title = mergeDialogCustomizer.getMultipleFileDialogTitle()
    init()

    popupCloseListener = MergeUIUtil.installPopupAutoCloseOnResize(rootPane)
  }

  override fun createCenterPanel(): JComponent {
    return mergePanel.centerComponent
  }

  override fun createSouthPanel(): JComponent? {
    return mergePanel.southComponent
  }

  // The south panel holds the buttons, because their state changes with the table
  override fun createActions(): Array<Action> = emptyArray()

  override fun dispose() {
    StoreReloadManager.getInstance(project).unblockReloadingProjectOnExternalChanges()
    SwingUtilities.getWindowAncestor(rootPane)?.removeComponentListener(popupCloseListener)
    super.dispose()
    model.revertAbandonedDocuments()
  }

  private fun getModalTaskOwner(): ModalTaskOwner {
    val pane = rootPane
    if (pane != null) return ModalTaskOwner.component(pane)
    return ModalTaskOwner.project(project)
  }

  @NonNls
  override fun getDimensionServiceKey(): String = "MultipleFileMergeDialog"
  override fun getPreferredFocusedComponent(): JComponent = mergePanel.table

  @JvmSuppressWildcards
  protected open fun beforeResolve(files: Collection<VirtualFile>): Boolean {
    return true
  }

  @Throws(ProcessCanceledException::class)
  @RequiresBlockingContext
  @RequiresEdt
  private fun resolveAutomatically() {
    // Resolve in the order shown in the table, makes the UX a bit better
    val files = model.getUnresolvedFiles().sortedWith(mergePanel.fileComparator)
    val filesToResolve = if (files.isNotEmpty() && beforeResolve(files)) files else emptyList()

    runWithErrorHandling {
      runWithModalProgressBlocking(getModalTaskOwner(), "") {
        model.resolveSimpleConflicts(filesToResolve)
      }
    }
  }

  @RequiresEdt
  private fun acceptSideForSelection(files: List<VirtualFile>, side: Side, from: SideAppliedFrom) {
    val mergeSide = when (side) {
      Side.LEFT -> MergeSide.LEFT
      Side.RIGHT -> MergeSide.RIGHT
    }
    MergeStatisticsCollector.logSideAppliedOnTable(project, mergeSide, from, files.size)
    runWithErrorHandling {
      runWithModalProgressBlocking(getModalTaskOwner(),
                                   VcsBundle.message("multiple.file.merge.dialog.progress.title.resolving.conflicts")) {
        val acceptance = model.prepareSideAcceptance(files)
        val isConfirmed = withContext(Dispatchers.EDT) { confirmSideForModels(acceptance.filesWithModel, side) }
        // Cancel keeps all the files, also the files without a merge model
        if (!isConfirmed) return@runWithModalProgressBlocking
        withContext(Dispatchers.EDT) { model.acceptSideForModels(side, acceptance.filesWithModel) }
        acceptSideForFiles(side, acceptance.filesWithoutModel)
      }
    }
    closeIfAllProcessed()
  }

  /**
   * Returns false when the user cancels the Accept, to keep the resolved changes of the merge models of the [files].
   * Asks only when a file has resolved changes.
   */
  @RequiresEdt
  private fun confirmSideForModels(files: List<VirtualFile>, side: Side): Boolean {
    val state = model.state.value
    if (files.none { (state[it]?.changes?.resolved ?: 0) > 0 }) return true
    val [yoursLabel, theirsLabel] = mergePanel.yoursAndTheirsLabels
    return MessageDialogBuilder
      .yesNo(VcsBundle.message("multiple.file.iterative.merge.accept.confirmation.title"),
             VcsBundle.message("multiple.file.iterative.merge.accept.confirmation.message",
                               files.size,
                               side.select(yoursLabel, theirsLabel)))
      .yesText(VcsBundle.message("multiple.file.iterative.merge.accept.confirmation.yes"))
      .noText(CommonBundle.getCancelButtonText())
      .icon(Messages.getQuestionIcon())
      .ask(project)
  }

  private suspend fun acceptSideForFiles(side: Side, files: List<VirtualFile>) {
    if (files.isEmpty()) return

    if (!beforeResolve(files)) {
      return
    }

    runCatching {
      model.acceptSide(side, files)
    }.getOrHandleException {
      withContext(Dispatchers.EDT) {
        Messages.showErrorDialog(contentPanel, VcsBundle.message(
          "multiple.file.merge.dialog.message.error.saving.merged.data",
          it.message))
      }
    }
  }

  /**
   * Returns false when the user keeps the resolution of the [files].
   */
  @RequiresEdt
  private fun revertResolution(files: List<VirtualFile>): Boolean {
    val isConfirmed = MessageDialogBuilder
      .yesNo(VcsBundle.message("multiple.file.iterative.merge.revert.confirmation.title"),
             VcsBundle.message("multiple.file.iterative.merge.revert.confirmation.message", files.size))
      .yesText(CommonBundle.message("button.revert"))
      .noText(CommonBundle.getCancelButtonText())
      .icon(Messages.getQuestionIcon())
      .ask(project)
    if (isConfirmed) {
      model.revertResolution(files)
    }
    return isConfirmed
  }

  @RequiresEdt
  private fun closeIfAllProcessed() {
    if (model.state.value.unprocessedFiles.isEmpty()) {
      doCancelAction()
    }
    else {
      mergePanel.table.requestFocusInWindow()
    }
  }

  override fun doCancelAction() {
    if (!confirmClose()) return
    MergeStatisticsCollector.logDialogClosed(project)
    finishResolution()
    super.doCancelAction()
  }

  var shouldFinishMergeAfterClosing: Boolean = false
    private set

  /**
   * Returns false when the user keeps the dialog open. The dialog asks at each close by Close, Esc, or the window close button.
   */
  private fun confirmClose(): Boolean {
    return !model.state.value.hasPartiallyResolvedFiles ||
           MessageDialogBuilder.yesNo(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.title"),
                                      VcsBundle.message("multiple.file.iterative.merge.close.confirmation.message"))
             .yesText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.yes"))
             .noText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.no"))
             .ask(project)
  }

  fun acceptAndFinish() {
    shouldFinishMergeAfterClosing = true
    finishResolution()
    super.doCancelAction()
  }

  private fun onAcceptAndFinishClick() {
    MergeStatisticsCollector.logDialogAccept(project, model.state.value.areUnprocessedFilesResolvedAndReviewed)
    acceptAndFinish()
  }

  private fun finishResolution() {
    runWithModalProgressBlocking(getModalTaskOwner(),
                                 VcsBundle.message("multiple.file.merge.dialog.progress.title.applying.resolutions")) {
      model.applyResolvedFiles()
    }
  }

  @RequiresBlockingContext
  @RequiresEdt
  private fun showMergeDialog(selectedFiles: List<VirtualFile>, from: FileOpenedFrom) {
    // Only the files the user explicitly selected count as "intentionally" opened;
    // the rest are auto-advanced to by the dialog.
    val selected = selectedFiles.toHashSet()
    val files = model.getFilesToOpen(selectedFiles, mergePanel.fileComparator)
    if (files.isEmpty()) return
    if (!beforeResolve(files)) {
      return
    }

    runWithErrorHandling {
      for (file in files) {
        val howOpened = if (file in selected) FileOpenedHow.INTENTIONALLY else FileOpenedHow.AUTOMATICALLY
        val result = mergeViewerLauncher.showMergeViewer(file, from, howOpened, getModalTaskOwner())
        if (result == MergeResult.CANCEL) return@runWithErrorHandling
      }
    }

    closeIfAllProcessed()
  }

  @RequiresEdt
  private fun runWithErrorHandling(block: () -> Unit) {
    try {
      block()
    }
    catch (ex: VcsException) {
      Messages.showErrorDialog(contentPanel, VcsBundle.message("multiple.file.merge.dialog.error.loading.revisions.to.merge", ex.message))
    }
    catch (e: InvalidDiffRequestException) {
      when (e.cause) {
        is FileTooBigException -> {
          Messages.showErrorDialog(contentPanel,
                                   VcsBundle.message("multiple.file.merge.dialog.message.file.too.big.to.be.loaded"),
                                   VcsBundle.message("multiple.file.merge.dialog.title.can.t.show.merge.dialog"))
        }

        is ReadOnlyModificationException -> {
          Messages.showErrorDialog(contentPanel,
                                   DiffBundle.message("error.cant.resolve.conflicts.in.a.read.only.file"),
                                   VcsBundle.message("multiple.file.merge.dialog.title.can.t.show.merge.dialog"))
        }
        else -> {
          LOG.error(e)
          Messages.showErrorDialog(contentPanel, e.message, VcsBundle.message("multiple.file.merge.dialog.title.can.t.show.merge.dialog"))
        }
      }
    }
  }
}

private val LOG = Logger.getInstance(MultipleFileMergeDialog::class.java)