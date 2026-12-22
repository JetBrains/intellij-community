// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.diff.DiffRequestFactory
import com.intellij.diff.InvalidDiffRequestException
import com.intellij.diff.merge.MergeConflictModel
import com.intellij.diff.merge.MergeRediffResult
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.merge.MergeUtil
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.FileOpenedHow
import com.intellij.diff.statistics.FileOpenedOn
import com.intellij.diff.statistics.MagicWandResult
import com.intellij.diff.statistics.MergeFlow
import com.intellij.diff.statistics.MergeSide
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.diff.statistics.RevertUsedOn
import com.intellij.diff.statistics.SideAppliedFrom
import com.intellij.diff.util.DiffUtil
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.FileTooBigException
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vcs.changes.ui.ChangesComparator
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.platform.util.progress.reportSequentialProgress
import com.intellij.platform.util.progress.withProgressText
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.vcs.VcsDisposable
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/**
 * The state and the operations of [MultipleFileMergeDialog]. The operations run in the [coroutineScope] one at a time, and they show
 * their modal progress over the [modalTaskOwner]. An operation publishes a merge request to show in the merge viewer and the messages
 * for the user in [state], and the dialog shows them.
 *
 * A file is resolved when its merge model has no unresolved change.
 * A file is processed when the merge session knows its resolution. A processed file leaves the dialog.
 *
 * @param beforeResolve prepares the files for a resolution, for example opens them for edit. It returns false to keep them as they are.
 *   The model calls it on the EDT before Resolve All Simple Conflicts and before it opens files in the merge viewer, and on a background
 *   thread under the modal progress of Accept Yours/Theirs.
 * @param modalTaskOwner the window over which the operations show their modal progress.
 * @param parentDisposable ends the model: its disposal cancels the operations and disposes the merge models.
 */
internal class MultipleFileMergeModel(
  private val project: Project,
  files: List<VirtualFile>,
  private val mergeProvider: MergeProvider,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  private val vcsConfiguration: VcsConfiguration,
  private val beforeResolve: (List<VirtualFile>) -> Boolean,
  private val modalTaskOwner: ModalTaskOwner,
  parentDisposable: Disposable,
) {
  private val coroutineScope = VcsDisposable.getInstance(project).childScope("MultipleFileMergeModel", parentDisposable)
  val mergeSession: MergeSession = mergeProvider.createMergeSession(files)
  private val dataHolder = MergeConflictIterativeDataHolder(project, parentDisposable)

  /**
   * The snapshot of the conflicts. The model publishes a new one after each of its changes, and after each result of the merge viewer.
   */
  val state: StateFlow<MergeConflictsState>
    field = MutableStateFlow(MergeConflictsState(
      files = files.map { file ->
        ConflictFileState(file = file,
                          isProcessed = false,
                          canMerge = mergeSession.canMerge(file),
                          canAcceptRevision = mergeSession.canAcceptRevision(file),
                          changes = null)
      },
      isGroupedByDirectory = vcsConfiguration.GROUP_MULTIFILE_MERGE_BY_DIRECTORY,
    ))

  /** Completes when the merge viewer of [MergeConflictsState.mergeRequestToShow] closes. */
  @Volatile
  private var viewerClosed: CompletableDeferred<Unit>? = null

  /** How many times each file has been opened in the merge viewer (1 on the first open). */
  private val fileOpenCounts = mutableMapOf<VirtualFile, Int>()

  /**
   * The number of files whose revisions load at a time. A load waits for the processes of the VCS, and each process needs a core of the
   * CPU. So by default it is the number of cores, but at least 8. The registry key `vcs.merge.parallel.revision.loads` can set it.
   */
  private val parallelRevisionLoads = Registry.intValue("vcs.merge.parallel.revision.loads", 0).takeIf { it > 0 }
                                      ?: Runtime.getRuntime().availableProcessors().coerceAtLeast(8)

  /** Runs the loads of the revisions of the dialog, at most [parallelRevisionLoads] at a time. */
  private val revisionLoadDispatcher = Dispatchers.IO.limitedParallelism(parallelRevisionLoads)

  /**
   * The loads of the revisions of the files. The conflict of a file stays the same while the dialog is open, so the model loads the
   * revisions of each file once, also when the user opens the file again in the merge viewer. A preload, the steps of an operation and an
   * open share the load of a file. The dialog never shows a processed file again, so the model drops its revisions, see
   * [markFilesProcessed].
   */
  private val mergeDataLoads = FileLoads(revisionLoadDispatcher, compute = { file -> mergeProvider.loadRevisions(file) })

  /**
   * The loads of the titles of the merge viewer of the files. The [mergeDialogCustomizer] can read the VCS for them, so the preload of a
   * file computes them before the open, see [preloadFirstFileToOpen].
   */
  private val titleLoads = FileLoads(revisionLoadDispatcher, compute = { file ->
    loadMergeRequestTitles(mergeDialogCustomizer, file, mergeDataLoads.start(file, coroutineScope).await())
  })

  /** Waits for the selection to stay the same before it preloads a file, see [preloadFirstFileToOpen]. */
  private var pendingPreload: Job? = null

  /** Returns the files that wait for a resolution and have unresolved changes or no merge model. */
  private fun getUnresolvedFiles(): List<VirtualFile> = state.value.unprocessedFiles.filterNot { it.isResolved }.map { it.file }

  /**
   * Resets the changes of the [files] to the merge base and drops their merge models. Does nothing while an operation runs.
   */
  @RequiresEdt
  fun revertResolution(files: List<VirtualFile>) {
    if (state.value.isOperationRunning) return
    logRevert(files)
    dataHolder.removeFiles(files)
    publishChanges(files)
    // Resolve All Simple Conflicts can resolve the reverted changes again
    state.update { it.copy(autoResolve = it.autoResolve.allowingRunAgain()) }
  }

  /**
   * Groups the files of the table by their directories, or shows them flat. Keeps the choice for the next merge.
   */
  @RequiresEdt
  fun setGroupedByDirectory(isGrouped: Boolean) {
    vcsConfiguration.GROUP_MULTIFILE_MERGE_BY_DIRECTORY = isGrouped
    state.update { it.copy(isGroupedByDirectory = isGrouped) }
  }

  /**
   * Resolves each change of the unresolved files that has a simple resolution, in the order of the table.
   * Publishes the result in [MergeConflictsState.autoResolve], also for no file, and after an error or a cancellation.
   * A file that does not load keeps its conflicts, and the run goes on with the next file. The message about the first such file
   * goes to [MergeConflictsState.message].
   */
  @RequiresEdt
  fun resolveSimpleConflicts() {
    launchOperation {
      // Resolve in the order of the table
      val tableOrder = ChangesComparator.getVirtualFileComparator(!state.value.isGroupedByDirectory)
      val unresolvedFiles = getUnresolvedFiles().sortedWith(tableOrder)
      val isPrepared = unresolvedFiles.isNotEmpty() && withContext(Dispatchers.EDT) { beforeResolve(unresolvedFiles) }
      val files = if (isPrepared) unresolvedFiles else emptyList()
      val errors = mutableListOf<MergeConflictsMessage>()
      withModalProgress(modalTaskOwner, "", TaskCancellation.cancellable()) {
        startMergeDataLoads(files.filterNot(mergeProvider::isBinary))
        val before = state.updateAndGet { it.copy(autoResolve = AutoResolveState.Running) }
        try {
          withProgressText(VcsBundle.message("multiple.file.merge.modal.progress.title.resolving.conflicts")) {
            reportSequentialProgress(files.size) { reporter ->
              for ([index, file] in files.withIndex()) {
                reporter.itemStep(VcsBundle.message("multiple.file.merge.modal.progress.resolving.file", index + 1, files.size)) {
                  // A binary file gets no merge model, so its revisions do not load
                  val modelResult = if (mergeProvider.isBinary(file)) MergeModelResult.Skipped else prepareMergeModel(file)
                  when (modelResult) {
                    MergeModelResult.Prepared -> edtWriteAction {
                      changeModels(listOf(file)) { it.resolveAllChangesAutomatically() }
                    }
                    // Such a file has no simple resolution
                    MergeModelResult.Skipped -> Unit
                    is MergeModelResult.Failed -> errors.add(modelResult.message)
                  }
                }
              }
            }
          }
        }
        finally {
          // Each step published the changes of its file
          val after = state.value
          logAutoResolve(before, after)
          val isCancelled = !currentCoroutineContext().isActive
          // After a cancellation or a load error, the action can run again
          val result = createFinishedState(before, after, canRunAgain = isCancelled || errors.isNotEmpty())
          state.update { it.copy(autoResolve = result, message = errors.firstOrNull() ?: it.message) }
        }
      }
    }
  }

  private fun logRevert(files: List<VirtualFile>) {
    val current = state.value
    val anyResolved = files.any { current[it]?.isResolved == true }
    val anyUnresolved = files.any { current[it]?.isResolved != true }
    val usedOn = when {
      anyResolved && anyUnresolved -> RevertUsedOn.BOTH
      anyResolved -> RevertUsedOn.RESOLVED
      else -> RevertUsedOn.UNRESOLVED
    }
    MergeStatisticsCollector.logRevertUsedOnTable(project, files.size, usedOn)
  }

  private fun logAutoResolve(before: MergeConflictsState, after: MergeConflictsState) {
    // Report the effect on each file, so the distribution of the outcomes can be counted,
    // and one session event with the best result of this run
    var bestOfRun: MagicWandResult? = null
    for (fileAfter in after.files) {
      val fileBefore = before[fileAfter.file]
      val fileResult = computeMagicWandResult(
        resolvedByAutoResolve = fileAfter.resolvedChanges - (fileBefore?.resolvedChanges ?: 0),
        unresolvedAfter = fileAfter.unresolvedChanges,
        newlyResolvedConflicts = fileAfter.resolvedConflicts - (fileBefore?.resolvedConflicts ?: 0),
      )
      MergeStatisticsCollector.logMagicWandPressed(project, fileResult)
      bestOfRun = bestMagicWandResultOf(bestOfRun, fileResult)
    }
    bestOfRun?.let { MergeStatisticsCollector.logMagicWandSession(project, it) }
  }

  /**
   * Accepts the [side] for the [files]. Each change of a merge model takes the side, and the merge session accepts the side of each
   * other file. The caller asks the user first when a file has resolved changes, because the accept discards them.
   */
  @RequiresEdt
  fun acceptSide(files: List<VirtualFile>, side: Side, from: SideAppliedFrom) {
    launchOperation {
      val mergeSide = when (side) {
        Side.LEFT -> MergeSide.LEFT
        Side.RIGHT -> MergeSide.RIGHT
      }
      MergeStatisticsCollector.logSideAppliedOnTable(project, mergeSide, from, files.size)
      withModalProgress(modalTaskOwner, "", TaskCancellation.cancellable()) {
        withProgressText(side.acceptProgressText) {
          val acceptance = prepareSideAcceptance(files)
          withContext(Dispatchers.EDT) { acceptSideForModels(side, acceptance.filesWithModel) }
          val filesWithoutModel = acceptance.filesWithoutModel
          if (filesWithoutModel.isEmpty() || !beforeResolve(filesWithoutModel)) return@withProgressText
          // A MergeSessionEx runs a VCS command. Any other session gets the content of the side.
          val errors = when (val session = mergeSession) {
            is MergeSessionEx -> acceptSideWithSession(session, side, filesWithoutModel)
            else -> acceptSideViaContent(side, filesWithoutModel)
          }
          state.update { it.copy(message = errors.firstOrNull() ?: it.message) }
        }
      }
    }
  }

  /**
   * Accepts the [side] for each change of the merge models of the [files].
   */
  @RequiresEdt
  private fun acceptSideForModels(side: Side, files: List<VirtualFile>) {
    changeModels(files) { it.acceptRevisionForSide(side) }
  }

  /**
   * Opens the [selectedFiles] in the merge viewer, then the other files to resolve or to review, until the user cancels a viewer.
   * Opens nothing when the hook before a resolution refuses the files.
   */
  @RequiresEdt
  fun showMergeViewers(selectedFiles: List<VirtualFile>, from: FileOpenedFrom) {
    launchOperation {
      val files = getFilesToOpen(selectedFiles)
      if (files.isEmpty() || !withContext(Dispatchers.EDT) { beforeResolve(files) }) return@launchOperation
      // Only the files the user explicitly selected count as "intentionally" opened;
      // the rest are auto-advanced to by the dialog.
      val selected = selectedFiles.toHashSet()
      for ((index, file) in files.withIndex()) {
        // The viewer opens the next file after this one, so its revisions and titles load while the user resolves this file
        files.getOrNull(index + 1)?.let { next -> titleLoads.start(next, coroutineScope) }
        val howOpened = if (file in selected) FileOpenedHow.INTENTIONALLY else FileOpenedHow.AUTOMATICALLY
        if (showMergeViewer(file, from, howOpened) == MergeResult.CANCEL) break
      }
    }
  }

  /**
   * Loads the [file] into the merge viewer, and returns the result of the viewer.
   */
  private suspend fun showMergeViewer(file: VirtualFile, from: FileOpenedFrom, howOpened: FileOpenedHow): MergeResult {
    var mergeResult: MergeResult? = null
    val result = withModalProgress(modalTaskOwner,
                                   VcsBundle.message("multiple.file.merge.dialog.progress.title.loading.revisions"),
                                   TaskCancellation.cancellable()) {
      val requestResult = loadMergeRequest(file, configure = {
        // Waits for the titles of the preload of the file, or computes them
        withTitles(titleLoads.start(file, coroutineScope).await())
        withCallback { result: MergeResult ->
          mergeResult = result
          val resolution = applyViewerResult(file, result)
          if (resolution != null) {
            runWithModalProgressBlocking(modalTaskOwner,
                                         VcsBundle.message("multiple.file.merge.dialog.progress.title.resolving.conflicts")) {
              markFilesProcessed(listOf(file), resolution)
            }
          }
        }
      })
      when (requestResult) {
        is MergeRequestResult.Loaded -> when (val modelResult = prepareMergeModel(file, requestResult.request)) {
          // The merge viewer shows the file also without a merge model
          MergeModelResult.Prepared, MergeModelResult.Skipped -> requestResult
          is MergeModelResult.Failed -> MergeRequestResult.Failed(modelResult.message)
        }
        is MergeRequestResult.Failed -> requestResult
      }
    }
    val mergeRequest = when (result) {
      is MergeRequestResult.Loaded -> result.request
      is MergeRequestResult.Failed -> {
        // The run stops, as after a cancel of the merge viewer
        state.update { it.copy(message = result.message) }
        return MergeResult.CANCEL
      }
    }

    val times = fileOpenCounts.getOrDefault(file, 0) + 1
    fileOpenCounts[file] = times
    val usedOn = if (state.value[file]?.isResolved == true) FileOpenedOn.RESOLVED else FileOpenedOn.UNRESOLVED
    MergeStatisticsCollector.logFileOpened(project, times, from, usedOn, howOpened)

    // Tag the request so the three-side merge viewer reports the same flow for its own events (side.applied / revert.used in the viewer).
    mergeRequest.putUserData(MergeStatisticsCollector.MERGE_FLOW_KEY, MergeFlow.ITERATIVE)
    val viewerClosed = CompletableDeferred<Unit>()
    this.viewerClosed = viewerClosed
    state.update { it.copy(mergeRequestToShow = mergeRequest) }
    viewerClosed.await()
    // The viewer is modal, so it reports its result before it closes
    return mergeResult!!
  }

  /**
   * Tells the running operation that the merge viewer of [MergeConflictsState.mergeRequestToShow] closed, or failed with the [error].
   */
  @RequiresEdt
  fun onMergeViewerClosed(error: Throwable? = null) {
    state.update { it.copy(mergeRequestToShow = null) }
    val viewerClosed = viewerClosed ?: return
    this.viewerClosed = null
    if (error == null) viewerClosed.complete(Unit) else viewerClosed.completeExceptionally(error)
  }

  /**
   * Removes the message that the user saw.
   */
  @RequiresEdt
  fun dismissMessage() {
    state.update { it.copy(message = null) }
  }

  /**
   * Runs the [operation] of an action of the user, unless another operation runs. Publishes the run in
   * [MergeConflictsState.isOperationRunning] from this call to the end of the operation.
   */
  @RequiresEdt
  private fun launchOperation(operation: suspend () -> Unit) {
    // Publish the run before the coroutine starts, so that a close or a Revert in between sees it
    if (state.getAndUpdate { it.copy(isOperationRunning = true) }.isOperationRunning) return
    // A preload that still waits for the selection would load the files of the operation a second time
    pendingPreload?.cancel()
    coroutineScope.launch(Dispatchers.Default + ModalityState.current().asContextElement()) {
      operation()
    }.invokeOnCompletion(handler = { _ ->
      // The handler ends the run also when the coroutine never starts, because its scope is cancelled
      state.update { it.copy(isOperationRunning = false) }
    })
  }

  /**
   * Waits for the end of the operation that an action of the user started. A join of its job can return before the completion handler
   * publishes the end, so it waits for the published state.
   */
  @VisibleForTesting
  suspend fun awaitOperation() {
    state.first { !it.isOperationRunning }
  }

  /**
   * Returns the [selectedFiles], then the unresolved files, then the resolved files that the user did not review.
   * It skips a file that the merge session cannot merge by its content.
   */
  private fun getFilesToOpen(selectedFiles: List<VirtualFile>): List<VirtualFile> {
    val current = state.value
    val tableOrder = ChangesComparator.getVirtualFileComparator(!current.isGroupedByDirectory)
    // 1. Selected files (sorted)
    val selected = selectedFiles.sortedWith(tableOrder)

    // 2. Unresolved files (sorted)
    val unresolved = getUnresolvedFiles().sortedWith(tableOrder)

    // 3. Resolved but not reviewed files (sorted)
    val resolvedNotReviewed = current.unprocessedFiles
      .filter { it.isResolved && it.changes?.isReviewed != true }
      .map { it.file }
      .sortedWith(tableOrder)

    // Combine and remove duplicates while preserving the order
    return buildList {
      addAll(selected)
      addAll(unresolved)
      addAll(resolvedNotReviewed)
    }.distinct().filter { current[it]?.canMerge == true }
  }

  /**
   * Loads the revisions of the [file] and builds its merge request. The [configure] function sets the titles and the callback of the
   * merge viewer.
   */
  private suspend fun loadMergeRequest(file: VirtualFile, configure: suspend MergeRequestBuilder.() -> Unit = {}): MergeRequestResult {
    val mergeData = try {
      mergeDataLoads.start(file, coroutineScope).await()
    }
    catch (e: VcsException) {
      // The merge provider reports an error of the load with an exception
      return MergeRequestResult.Failed(MergeConflictsMessage.RevisionsNotLoaded(file, e.message))
    }
    return MergeRequestBuilder(project, mergeProvider, file, mergeData).also { it.configure() }.build()
  }

  /**
   * Prepares the merge model of the [file]. A file that the merge session cannot merge by its content is [MergeModelResult.Skipped].
   * Accept Yours/Theirs resolves a file without a merge model through the merge session.
   */
  @VisibleForTesting
  suspend fun prepareMergeModel(file: VirtualFile): MergeModelResult {
    if (!mergeSession.canMerge(file)) return MergeModelResult.Skipped
    return when (val requestResult = loadMergeRequest(file)) {
      is MergeRequestResult.Loaded -> prepareMergeModel(file, requestResult.request)
      is MergeRequestResult.Failed -> MergeModelResult.Failed(requestResult.message)
    }
  }

  /**
   * Prepares the merge model of the [file] for its merge [request], and publishes its changes.
   */
  private suspend fun prepareMergeModel(file: VirtualFile, request: MergeRequest): MergeModelResult =
    when (val preparation = dataHolder.prepareModelIfSupported(file, request)) {
      is MergeModelPreparation.Prepared -> {
        withContext(Dispatchers.EDT) { publishChanges(listOf(file)) }
        MergeModelResult.Prepared
      }
      MergeModelPreparation.Unsupported -> MergeModelResult.Skipped
      is MergeModelPreparation.Failed -> when (preparation.failure) {
        MergeRediffResult.TooBig -> MergeModelResult.Skipped
        MergeRediffResult.ReadOnlyOutput -> MergeModelResult.Failed(MergeConflictsMessage.ReadOnlyFile(file))
      }
    }

  /**
   * Sorts the [files] of an Accept Yours/Theirs by the way that accepts their side. A text file that the iterative resolution
   * supports gets a merge model. A binary file, a file that cannot be merged by its content, a file that does not load, and any other
   * file get none. Each file is a step of the progress.
   */
  @VisibleForTesting
  suspend fun prepareSideAcceptance(files: List<VirtualFile>): SideAcceptance = coroutineScope {
    startMergeDataLoads(files.filterNot(mergeProvider::isBinary))
    val filesWithModel = mutableListOf<VirtualFile>()
    val filesWithoutModel = mutableListOf<VirtualFile>()
    reportSequentialProgress(files.size) { reporter ->
      files.forEachIndexed { index, file ->
        reporter.itemStep(VcsBundle.message("multiple.file.merge.modal.progress.resolving.file", index + 1, files.size)) {
          val modelResult = if (mergeProvider.isBinary(file)) MergeModelResult.Skipped else prepareMergeModel(file)
          when (modelResult) {
            MergeModelResult.Prepared -> filesWithModel.add(file)
            MergeModelResult.Skipped, is MergeModelResult.Failed -> filesWithoutModel.add(file)
          }
        }
      }
    }
    SideAcceptance(filesWithModel, filesWithoutModel)
  }

  /**
   * Starts to load the revisions of the [files] that the merge session can merge, in their order and at most
   * [parallelRevisionLoads] at a time. Each load waits for a command of the VCS, so the loads run in parallel while the caller
   * builds the merge models in order. The step of a file waits for the load of the file, so that no file loads twice. The loads end
   * with the operation.
   */
  private fun CoroutineScope.startMergeDataLoads(files: List<VirtualFile>) {
    files.filter(mergeSession::canMerge).forEach { file -> mergeDataLoads.start(file, this) }
  }

  /**
   * Starts to load the revisions of the file that [showMergeViewers] opens first for the [selectedFiles]. The model waits for
   * [PRELOAD_DELAY] first, so that a selection that changes fast loads nothing. It loads nothing while an operation runs.
   */
  @RequiresEdt
  fun preloadFirstFileToOpen(selectedFiles: List<VirtualFile>) {
    pendingPreload?.cancel()
    if (state.value.isOperationRunning) return
    pendingPreload = coroutineScope.launch(Dispatchers.Default) {
      delay(PRELOAD_DELAY)
      getFilesToOpen(selectedFiles).firstOrNull()?.let { file -> titleLoads.start(file, coroutineScope) }
    }
  }

  /**
   * Accepts the [side] for the [files] with a command of the VCS. Returns the message about the files when the command fails.
   */
  private fun acceptSideWithSession(session: MergeSessionEx, side: Side, files: List<VirtualFile>): List<MergeConflictsMessage> {
    val resolution = side.toMergeResolution()
    try {
      session.acceptFilesRevisions(files, resolution)
    }
    catch (e: VcsException) {
      // The VCS reports an error of the command with an exception
      return listOf(MergeConflictsMessage.SideNotAccepted(files, e.message))
    }
    for (file in files) {
      checkMarkModifiedProject(project, file)
    }

    markFilesProcessed(files, resolution)
    return emptyList()
  }

  /**
   * Writes the content of the [side] into each of the [files]. A file that fails keeps its conflict, and the accept goes on with the
   * next file. Returns the messages about the files that failed.
   */
  private suspend fun acceptSideViaContent(side: Side, files: List<VirtualFile>): List<MergeConflictsMessage> {
    val resolution = side.toMergeResolution()
    return files.mapNotNull { file ->
      val data = try {
        mergeDataLoads.start(file, coroutineScope).await()
      }
      catch (e: VcsException) {
        // The merge provider reports an error of the load with an exception
        return@mapNotNull MergeConflictsMessage.RevisionsNotLoaded(file, e.message)
      }
      withContext(Dispatchers.EDT) { writeSideContent(file, side, data) }?.let { return@mapNotNull it }
      checkMarkModifiedProject(project, file)
      markFilesProcessed(listOf(file), resolution)
      null
    }
  }

  /**
   * Writes the content of the [side] into the [file]. Returns the message about the file when it cannot be written.
   */
  @RequiresEdt
  private fun writeSideContent(file: VirtualFile, side: Side, data: MergeData): MergeConflictsMessage? {
    if (!DiffUtil.makeWritable(project, file)) return MergeConflictsMessage.ReadOnlyFile(file)
    try {
      writeCommandAction(project).withName(side.acceptCommandName).run<IOException> {
        file.setBinaryContent(side.select(data.CURRENT, data.LAST))
      }
    }
    catch (e: IOException) {
      LOG.warn("Cannot write the accepted side into ${file.presentableUrl}", e)
      return MergeConflictsMessage.CannotWriteFile(file)
    }
    return null
  }

  // Under the hood this is calling [com.intellij.dvcs.repo.VcsRepositoryManager.getRepositoryForRoot(com.intellij.openapi.vfs.VirtualFile)]
  // that needs to be done in a background thread
  @VisibleForTesting
  @RequiresBackgroundThread
  fun markFilesProcessed(files: List<VirtualFile>, resolution: MergeSession.Resolution) {
    mergeSession.conflictResolvedForFiles(files, resolution)
    val processedFiles = files.toSet()
    state.update { current ->
      current.copy(files = current.files.map { if (it.file in processedFiles) it.copy(isProcessed = true) else it })
    }
    files.forEach(mergeDataLoads::remove)

    VcsDirtyScopeManager.getInstance(project).filesDirty(files, emptyList())
  }

  /**
   * Applies the resolutions under a modal progress, see [applyResolvedFiles]. Unlike the other actions, it blocks until it ends, because
   * a contributed action, such as Resolve with Agent, starts its own work right after the close of the dialog.
   */
  @RequiresEdt
  fun finishResolution() {
    runWithModalProgressBlocking(modalTaskOwner, "") {
      applyResolvedFiles()
    }
  }

  /**
   * Saves each resolved file, then marks the saved files processed. A file that stays unsaved stays unprocessed. The merge session marks
   * the files of each resolution in one call. When the call fails, its files stay unprocessed, and the close goes on with the other
   * resolutions. Thus the close of the dialog always ends.
   */
  private suspend fun applyResolvedFiles() {
    val resolvedFiles = withContext(Dispatchers.EDT) { dataHolder.getResolvedFilesAndModels() }
    withProgressText(VcsBundle.message("multiple.file.merge.modal.progress.applying.resolutions")) {
      val savedFiles = saveResolvedFiles(resolvedFiles)
      // The saves fill the progress. A mark is one command of the VCS for the files of a resolution, and the progress cannot move
      // during it, so the marks run after the progress is full.
      savedFiles.groupBy({ it.value.chosenSide.toMergeResolution() }, { it.key }).forEach { [resolution, files] ->
        try {
          markFilesProcessed(files, resolution)
        }
        catch (e: Exception) {
          // The merge session runs the code of the VCS, and it declares no exception
          rethrowControlFlowException(e)
          LOG.error("Cannot mark ${files.joinToString { it.presentableUrl }} as resolved", e)
        }
      }
    }
  }

  /**
   * Saves the [resolvedFiles] a few at a time, and returns the saved ones. Each file is a step of the progress.
   */
  private suspend fun saveResolvedFiles(
    resolvedFiles: Map<VirtualFile, MergeConflictModel>,
  ): List<Map.Entry<VirtualFile, MergeConflictModel>> = reportSequentialProgress(resolvedFiles.size) { reporter ->
    var visitedFiles = 0
    resolvedFiles.entries.chunked(FILES_SAVED_AT_ONCE).flatMap { chunk ->
      visitedFiles += chunk.size
      val text = VcsBundle.message("multiple.file.merge.modal.progress.resolving.file", visitedFiles, resolvedFiles.size)
      reporter.sizedStep(chunk.size, text) {
        edtWriteAction { chunk.filter { saveDocument(it.key) } }
      }.onEach { checkMarkModifiedProject(project, it.key) }
    }
  }

  /**
   * Records the [result] of the merge viewer for the [file].
   * Returns the resolution to mark the file processed with, or null when the file stays unprocessed.
   */
  @VisibleForTesting
  @RequiresEdt
  fun applyViewerResult(file: VirtualFile, result: MergeResult): MergeSession.Resolution? {
    changeModels(listOf(file)) { mergeModel ->
      mergeModel.markReviewed()
      mergeModel.chosenSide = when (result) {
        MergeResult.LEFT -> Side.LEFT
        MergeResult.RIGHT -> Side.RIGHT
        MergeResult.CANCEL -> mergeModel.chosenSide // no-op, keep the last chosen
        MergeResult.RESOLVED -> null
      }
    }
    if (result == MergeResult.CANCEL) return null

    // applyResolvedFiles saves and marks an iteratively resolved file
    if (state.value[file]?.isResolved == true || !runWriteAction { saveDocument(file) }) return null
    checkMarkModifiedProject(project, file)
    return getSessionResolution(result)
  }

  /**
   * Runs [change] on the merge model of each of the [files] that has one, and publishes their changes at its end.
   * The state copies the changes of the merge models, so each change of a merge model in this class goes through this function.
   */
  @RequiresEdt
  private fun changeModels(files: Collection<VirtualFile>, change: (MergeConflictModel) -> Unit) {
    files.forEach { file -> dataHolder.getMergeConflictModel(file)?.let(change) }
    publishChanges(files)
  }

  /**
   * Publishes the changes of the merge models of the [files] in [state].
   */
  @RequiresEdt
  private fun publishChanges(files: Collection<VirtualFile>) {
    val changes = files.associateWith { file -> dataHolder.getMergeConflictModel(file)?.let(::createChangesState) }
    state.update { current ->
      current.copy(files = current.files.map { fileState ->
        if (fileState.file in changes) fileState.copy(changes = changes[fileState.file]) else fileState
      })
    }
  }

  /**
   * Opening the three-side viewer replaces the document of each opened file with the merge base. The model saves a document
   * only when it marks the file processed. Thus each unprocessed file keeps the merge base and its partial resolution in an
   * unsaved document. A later flush, for example by the VFS refresh in GitConflictResolver, would write that over the conflicted
   * file. Reload the on-disk content, so that a later flush does nothing. The dialog calls it after its disposal, so that the
   * models and their document listeners are gone and cannot react to the reload.
   *
   * IJPL-251324 Merge Revisions viewer: cancelling overwrites the conflicted file and marks it resolved
   */
  @RequiresEdt
  fun revertAbandonedDocuments() {
    val fileDocumentManager = FileDocumentManager.getInstance()
    state.value.unprocessedFiles.forEach { fileState ->
      val document = fileDocumentManager.getCachedDocument(fileState.file) ?: return@forEach
      if (fileDocumentManager.isDocumentUnsaved(document)) {
        fileDocumentManager.reloadFromDisk(document)
      }
    }
  }
}

/**
 * The files of an Accept Yours/Theirs, by the way that accepts their side.
 *
 * @property filesWithModel the text files that the iterative resolution supports.
 *   Accept takes the side in each change of their merge models.
 * @property filesWithoutModel the other files. The merge session accepts their side.
 */
internal class SideAcceptance(val filesWithModel: List<VirtualFile>, val filesWithoutModel: List<VirtualFile>)

/**
 * The titles of the merge viewer of a file.
 */
internal class MergeRequestTitles(
  val title: @NlsContexts.DialogTitle String?,
  val contentTitles: List<@NlsContexts.Label String?>,
  val titleCustomizers: MergeDialogCustomizer.DiffEditorTitleCustomizerList,
)

/**
 * Computes the titles of the merge viewer of the [file] with its [mergeData]. The [mergeDialogCustomizer] can read the VCS. A title that
 * fails stays empty.
 */
private fun loadMergeRequestTitles(
  mergeDialogCustomizer: MergeDialogCustomizer,
  file: VirtualFile,
  mergeData: MergeData,
): MergeRequestTitles = MergeRequestTitles(
  title = tryCompute { mergeDialogCustomizer.getMergeWindowTitle(file) },
  contentTitles = listOf(
    tryCompute { mergeDialogCustomizer.getLeftPanelTitle(file) },
    tryCompute { mergeDialogCustomizer.getCenterPanelTitle(file) },
    tryCompute { mergeDialogCustomizer.getRightPanelTitle(file, mergeData.LAST_REVISION_NUMBER) }
  ),
  titleCustomizers = tryCompute { mergeDialogCustomizer.getTitleCustomizerList(VcsUtil.getFilePath(file)) }
                     ?: MergeDialogCustomizer.DEFAULT_CUSTOMIZER_LIST,
)

/**
 * Runs one load of a value for each file, and keeps the value. The callers of a file share the load that runs or ended. A load runs on
 * the [dispatcher] and ends with the scope of the call that starts it. A failed or cancelled load leaves the map, so that the next call
 * loads the file again.
 */
private class FileLoads<T>(private val dispatcher: CoroutineDispatcher, private val compute: suspend (VirtualFile) -> T) {
  private val loads = ConcurrentHashMap<VirtualFile, Deferred<T>>()

  /** Returns the load of the [file] that runs or ended, or starts a load in the [scope]. */
  fun start(file: VirtualFile, scope: CoroutineScope): Deferred<T> {
    loads[file]?.let { return it }
    val result = CompletableDeferred<T>()
    loads.putIfAbsent(file, result)?.let { return it }
    // A failed or cancelled load leaves the map, so that the next call loads the file again
    result.invokeOnCompletion { cause -> if (cause != null) loads.remove(file, result) }
    val load = scope.launch(dispatcher) {
      try {
        result.complete(compute(file))
      }
      catch (e: Exception) {
        // The error goes to the callers of the load, not to the scope
        result.completeExceptionally(e)
        rethrowControlFlowException(e)
      }
    }
    // The scope can cancel the load before it runs
    load.invokeOnCompletion { cause -> if (cause != null) result.completeExceptionally(cause) }
    return result
  }

  /** Drops the value of the [file]. */
  fun remove(file: VirtualFile) {
    loads.remove(file)
  }
}

internal class MergeRequestBuilder(
  private val project: Project,
  private val mergeProvider: MergeProvider,
  private val file: VirtualFile,
  private val mergeData: MergeData,
) {
  private var titles: MergeRequestTitles? = null
  private var callback: ((MergeResult) -> Unit)? = null

  fun withTitles(titles: MergeRequestTitles) = apply { this.titles = titles }

  fun withCallback(cb: (MergeResult) -> Unit) = apply { callback = cb }

  fun build(requestFactory: DiffRequestFactory = DiffRequestFactory.getInstance()): MergeRequestResult {
    val byteContents = listOf(mergeData.CURRENT, mergeData.ORIGINAL, mergeData.LAST)
    val title = titles?.title
    val contentTitles = titles?.contentTitles ?: listOf(null, null, null)
    val request = try {
      if (mergeProvider.isBinary(file)) {
        requestFactory.createBinaryMergeRequest(project, file, byteContents, title, contentTitles, callback)
      }
      else {
        requestFactory.createMergeRequest(project, file, byteContents, mergeData.CONFLICT_TYPE, title, contentTitles, callback)
      }
    }
    catch (e: InvalidDiffRequestException) {
      LOG.warn("Cannot build the merge request for ${file.presentableUrl}. The file cannot load into the merge dialog.", e)
      // The request factory fails only when it cannot read the file. It also falls back to a binary request for a read-only output.
      val message = when (e.cause) {
        is FileTooBigException -> MergeConflictsMessage.FileTooBig(file)
        else -> MergeConflictsMessage.CannotReadFile(file)
      }
      return MergeRequestResult.Failed(message)
    }

    MergeUtils.putRevisionInfos(request, mergeData)
    titles?.titleCustomizers?.run {
      DiffUtil.addTitleCustomizers(request, listOf(leftTitleCustomizer, centerTitleCustomizer, rightTitleCustomizer))
    }
    return MergeRequestResult.Loaded(request)
  }
}

/**
 * The merge request of a file, or the message about why it did not load.
 */
internal sealed interface MergeRequestResult {
  data class Loaded(val request: MergeRequest) : MergeRequestResult

  data class Failed(val message: MergeConflictsMessage) : MergeRequestResult
}

/**
 * Tells if a file has a merge model, or why the file has none.
 */
internal sealed interface MergeModelResult {
  /** The file has a merge model. */
  data object Prepared : MergeModelResult

  /**
   * The file has no merge model, and the user needs no message. The merge session cannot merge the file by its content, the iterative
   * resolution does not support it, or its diff is too big.
   */
  data object Skipped : MergeModelResult

  /** The file has no merge model, and the user must see the [message]. */
  data class Failed(val message: MergeConflictsMessage) : MergeModelResult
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

private fun createFinishedState(
  before: MergeConflictsState,
  after: MergeConflictsState,
  canRunAgain: Boolean,
): AutoResolveState.Finished =
  AutoResolveState.Finished(resolvedChanges = after.files.sumOf { it.resolvedChanges } - before.files.sumOf { it.resolvedChanges },
                            unresolvedChanges = after.files.sumOf { it.unresolvedChanges },
                            filesWithUnresolvedChanges = after.files.count { it.unresolvedChanges > 0 },
                            canRunAgain = canRunAgain)

private val ConflictFileState.resolvedChanges: Int get() = changes?.resolved ?: 0
private val ConflictFileState.unresolvedChanges: Int get() = changes?.unresolved ?: 0
private val ConflictFileState.resolvedConflicts: Int get() = changes?.resolvedConflicts ?: 0

private fun createChangesState(mergeModel: MergeConflictModel): MergeChangesState {
  val changes = mergeModel.getAllChanges()
  return MergeChangesState(all = changes.size,
                           resolved = changes.count { it.isResolved },
                           resolvedConflicts = changes.count { it.isResolved && it.isConflict },
                           hasAutoResolvableChanges = mergeModel.hasAutoResolvableConflictedChanges(),
                           isReviewed = mergeModel.wasReviewed)
}

private fun <T> tryCompute(task: () -> T): T? {
  try {
    return task()
  }
  catch (e: VcsException) {
    LOG.warn(e)
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    LOG.error(e)
  }
  return null
}

private val LOG = logger<MultipleFileMergeModel>()

/**
 * The close of the dialog saves this number of files in one write action. A switch to the EDT costs more than the save of a file, and a
 * short write action lets the progress move.
 */
private const val FILES_SAVED_AT_ONCE = 10

/** The selection must stay the same for this time before the model preloads the revisions of a file. */
private val PRELOAD_DELAY = 100.milliseconds

private fun checkMarkModifiedProject(project: Project, file: VirtualFile) {
  MergeUtil.reportProjectFileChangeIfNeeded(project, file)
}

/**
 * Returns false when the document of the [file] stays unsaved, for example after an I/O error or a veto.
 * The caller must not mark such a file processed, because the VCS would take the old content on disk as the resolution.
 */
@RequiresWriteLock
private fun saveDocument(file: VirtualFile): Boolean {
  val fileDocumentManager = FileDocumentManager.getInstance()
  // FileDocumentManager keeps a strong reference to each unsaved document, so the GC cannot remove it from the cache.
  // Thus, a file without a cached document has no unsaved changes, and the disk already holds its content.
  val document = fileDocumentManager.getCachedDocument(file) ?: return true
  fileDocumentManager.saveDocument(document)
  return !fileDocumentManager.isDocumentUnsaved(document)
}

private fun Side?.toMergeResolution() = when (this) {
  Side.LEFT -> MergeSession.Resolution.AcceptedYours
  Side.RIGHT -> MergeSession.Resolution.AcceptedTheirs
  null -> MergeSession.Resolution.Merged
}

private fun getSessionResolution(result: MergeResult): MergeSession.Resolution = when (result) {
  MergeResult.LEFT -> MergeSession.Resolution.AcceptedYours
  MergeResult.RIGHT -> MergeSession.Resolution.AcceptedTheirs
  MergeResult.RESOLVED -> MergeSession.Resolution.Merged
  MergeResult.CANCEL -> throw IllegalArgumentException(result.name)
}

private val Side.acceptCommandName: @Nls String
  get() = when (this) {
    Side.LEFT -> VcsBundle.message("multiple.file.merge.dialog.command.name.accept.yours")
    Side.RIGHT -> VcsBundle.message("multiple.file.merge.dialog.command.name.accept.theirs")
  }

private val Side.acceptProgressText: @NlsContexts.ProgressText String
  get() = when (this) {
    Side.LEFT -> VcsBundle.message("multiple.file.merge.modal.progress.accepting.yours")
    Side.RIGHT -> VcsBundle.message("multiple.file.merge.modal.progress.accepting.theirs")
  }
