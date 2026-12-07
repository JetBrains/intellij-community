// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.CommonBundle
import com.intellij.configurationStore.StoreReloadManager
import com.intellij.diff.DiffManager
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.diff.statistics.SideAppliedFrom
import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vcs.AbstractVcsHelper
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.impl.MergeDialogResultImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.VisibleForTesting
import java.awt.event.ComponentAdapter
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * The Conflicts dialog. [showAndGetResult] shows it.
 */
class MultipleFileMergeDialog internal constructor(
  private val project: Project,
  files: List<VirtualFile>,
  mergeProvider: MergeProvider,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  beforeResolve: (Collection<VirtualFile>) -> Boolean = { true },
) : DialogWrapper(project) {
  private val model = MultipleFileMergeModel(project = project,
                                             files = files,
                                             mergeProvider = mergeProvider,
                                             mergeDialogCustomizer = mergeDialogCustomizer,
                                             vcsConfiguration = VcsConfiguration.getInstance(project),
                                             beforeResolve = beforeResolve,
                                             modalTaskOwner = getModalTaskOwner(),
                                             parentDisposable = disposable)

  /** The files that the dialog resolved, in the order of the dialog. */
  internal val processedFiles: List<VirtualFile> get() = model.state.value.processedFiles

  private var popupCloseListener: ComponentAdapter? = null

  private val mergePanel = MultipleFileMergePanel(
    project = project,
    state = model.state,
    columns = createConflictsColumns(mergeDialogCustomizer, model.mergeSession),
    mergeDialogCustomizer = mergeDialogCustomizer,
    rootPane = rootPane,
    onClose = ::doCancelAction,
    onAcceptAndFinish = ::onAcceptAndFinishClick,
    closeSourceUi = ::acceptAndFinish,
    acceptSideForSelection = ::acceptSide,
    revertResolution = ::revertResolution,
    showMergeViewers = model::showMergeViewers,
    preloadFirstFileToOpen = model::preloadFirstFileToOpen,
    resolveAutomatically = model::resolveSimpleConflicts,
    setGroupedByDirectory = model::setGroupedByDirectory,
  )

  /** True from the start of the close. The close itself marks the resolved files processed. */
  private var isClosing = false

  init {
    StoreReloadManager.getInstance(project).blockReloadingProjectOnExternalChanges()
    title = mergeDialogCustomizer.getMultipleFileDialogTitle()
    init()

    popupCloseListener = MergeUIUtil.installPopupAutoCloseOnResize(rootPane)

    rootPane.launchOnShow("MultipleFileMergeDialog") { handleStateChanges() }
    // The table selects no file, so the first open shows the first unresolved file
    model.preloadFirstFileToOpen(selectedFiles = emptyList())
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

  /** Waits for the end of the operation that an action of the user started. */
  @VisibleForTesting
  internal suspend fun awaitOperation() {
    model.awaitOperation()
  }

  /**
   * Handles each state of the model in the modality of the dialog. The merge viewer changes documents, so the handler runs on
   * [Dispatchers.EDT].
   *
   * Only this handler shows the merge viewer that an operation waits for. So a stop of the handler ends the wait of the operation.
   */
  @VisibleForTesting
  internal suspend fun handleStateChanges(): Nothing = withContext(Dispatchers.EDT) {
    try {
      model.state.collect { state ->
        // Each handler clears its field in the state, so the next state does not show it again
        state.mergeRequestToShow?.let(::showMergeViewer)
        state.message?.let(::showMessage)

        if (!isClosing && !state.isOperationRunning && state.unprocessedFiles.isEmpty()) {
          doCancelAction()
        }
      }
    }
    finally {
      model.onMergeViewerClosed(CancellationException("The Conflicts dialog shows no merge viewer anymore"))
    }
  }

  @RequiresEdt
  private fun showMergeViewer(mergeRequest: MergeRequest) {
    val error = runCatching { DiffManager.getInstance().showMerge(project, mergeRequest) }.exceptionOrNull()
    // The operation gets the error, as if it showed the viewer itself.
    // The operation also throws a control flow exception again, so the handler does not throw it and goes on.
    model.onMergeViewerClosed(error)
  }

  @RequiresEdt
  private fun showMessage(message: MergeConflictsMessage) {
    // Dismiss the message first, so that the next state does not show it again
    model.dismissMessage()
    Messages.showErrorDialog(contentPanel, getMessageText(message))
  }

  private fun getMessageText(message: MergeConflictsMessage): @Nls String {
    val [text, details] = when (message) {
      is MergeConflictsMessage.RevisionsNotLoaded -> {
        VcsBundle.message("multiple.file.merge.dialog.message.revisions.not.loaded", message.file.presentableUrl) to message.details
      }
      is MergeConflictsMessage.SideNotAccepted -> {
        val files = message.files.joinToString { it.presentableUrl }
        VcsBundle.message("multiple.file.merge.dialog.message.changes.not.accepted", files) to message.details
      }
      is MergeConflictsMessage.FileTooBig -> {
        VcsBundle.message("multiple.file.merge.dialog.message.file.too.big", message.file.presentableUrl) to null
      }
      is MergeConflictsMessage.CannotReadFile -> {
        VcsBundle.message("multiple.file.merge.dialog.message.file.not.read", message.file.presentableUrl) to null
      }
      is MergeConflictsMessage.ReadOnlyFile -> {
        VcsBundle.message("multiple.file.merge.dialog.message.file.read.only", message.file.presentableUrl) to null
      }
      is MergeConflictsMessage.CannotWriteFile -> {
        VcsBundle.message("multiple.file.merge.dialog.message.file.not.written", message.file.presentableUrl) to null
      }
    }
    // The details are the text of the VCS on a line of their own
    return if (details.isNullOrBlank()) text else VcsBundle.message("multiple.file.merge.dialog.message.with.details", text, details)
  }

  /**
   * Asks the user first when a file has resolved changes, because the accept discards them.
   */
  @RequiresEdt
  private fun acceptSide(files: List<VirtualFile>, side: Side, from: SideAppliedFrom) {
    val state = model.state.value
    val filesWithResolvedChanges = files.filter { (state[it]?.changes?.resolved ?: 0) > 0 }
    if (filesWithResolvedChanges.isNotEmpty() && !confirmAcceptSide(filesWithResolvedChanges, side)) return
    model.acceptSide(files, side, from)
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

  private fun confirmAcceptSide(files: List<VirtualFile>, side: Side): Boolean {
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

  /**
   * Returns false when the user keeps the dialog open. Asks only when the close loses a partial resolution.
   */
  private fun confirmClose(): Boolean {
    return !model.state.value.hasPartiallyResolvedFiles ||
           MessageDialogBuilder.yesNo(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.title"),
                                      VcsBundle.message("multiple.file.iterative.merge.close.confirmation.message"))
             .yesText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.yes"))
             .noText(VcsBundle.message("multiple.file.iterative.merge.close.confirmation.no"))
             .ask(project)
  }

  override fun doCancelAction() {
    // A running operation closes the dialog at its end, when no file waits for a resolution
    if (model.state.value.isOperationRunning) return
    if (!confirmClose()) return
    isClosing = true
    MergeStatisticsCollector.logDialogClosed(project)
    model.finishResolution()
    super.doCancelAction()
  }

  internal var shouldFinishMergeAfterClosing: Boolean = false
    private set

  private fun acceptAndFinish() {
    isClosing = true
    shouldFinishMergeAfterClosing = true
    model.finishResolution()
    super.doCancelAction()
  }

  private fun onAcceptAndFinishClick() {
    MergeStatisticsCollector.logDialogAccept(project, model.state.value.areUnprocessedFilesResolvedAndReviewed)
    acceptAndFinish()
  }

  companion object {
    /**
     * Shows the Conflicts dialog for the [files] and returns what the user resolved.
     *
     * @param beforeResolve prepares the files for a resolution, for example opens them for edit. It returns false to keep them as they
     *   are. The dialog calls it on the EDT before Resolve All Simple Conflicts and before it opens files in the merge viewer, and on a
     *   background thread under the modal progress of Accept Yours/Theirs.
     */
    @JvmStatic
    @JvmOverloads
    @RequiresEdt
    fun showAndGetResult(
      project: Project,
      files: List<VirtualFile>,
      mergeProvider: MergeProvider,
      mergeDialogCustomizer: MergeDialogCustomizer,
      beforeResolve: @JvmSuppressWildcards (Collection<VirtualFile>) -> Boolean = { true },
    ): AbstractVcsHelper.MergeDialogResult {
      val dialog = MultipleFileMergeDialog(project, files, mergeProvider, mergeDialogCustomizer, beforeResolve)
      dialog.show()
      return MergeDialogResultImpl(dialog.processedFiles, dialog.shouldFinishMergeAfterClosing)
    }
  }
}