// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.diff.DiffRequestFactory
import com.intellij.diff.InvalidDiffRequestException
import com.intellij.diff.merge.MergeConflictModel
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.merge.MergeUtil
import com.intellij.diff.statistics.MagicWandResult
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.diff.statistics.RevertUsedOn
import com.intellij.diff.util.DiffUtil
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.progress.reportSequentialProgress
import com.intellij.platform.util.progress.withProgressText
import com.intellij.ui.UIBundle
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The state and the operations of [MultipleFileMergeDialog] without its UI.
 *
 * A file is resolved when its merge model has no unresolved change.
 * A file is processed when the merge session knows its resolution. A processed file leaves the dialog.
 */
internal class MultipleFileMergeModel(
  private val project: Project,
  val files: List<VirtualFile>,
  private val mergeProvider: MergeProvider,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  parentDisposable: Disposable,
) {
  val mergeSession: MergeSession = mergeProvider.createMergeSession(files)
  private val dataHolder = MergeConflictIterativeDataHolder(project, parentDisposable)

  // markFilesProcessed changes the lists on a background thread, while the EDT reads them
  val unprocessedFiles: List<VirtualFile>
    field = CopyOnWriteArrayList(files)
  val processedFiles: List<VirtualFile>
    field = CopyOnWriteArrayList()

  /**
   * The snapshot of the conflicts. The model publishes a new one after each operation and each change of a merge model.
   */
  val state: StateFlow<MergeConflictsState>
    field = MutableStateFlow(MergeConflictsState(files.map { file ->
      ConflictFileState(file = file,
                        isProcessed = false,
                        canMerge = mergeSession.canMerge(file),
                        canAcceptRevision = mergeSession.canAcceptRevision(file),
                        changes = null)
    }))

  /** The merge models whose changes update [state], by their files. */
  private val observedModels = mutableMapOf<VirtualFile, MergeConflictModel>()

  /** True while an operation of this model changes the merge models. The operation publishes their changes once at its end. */
  private var isChangingModels = false

  @RequiresEdt
  fun getResolvedFiles(): Set<VirtualFile> = dataHolder.getResolvedFilesAndModels().keys

  @RequiresEdt
  fun getUnresolvedFiles(): List<VirtualFile> = unprocessedFiles - getResolvedFiles()

  /**
   * Resets the changes of the [files] to the merge base and drops their merge models.
   */
  @RequiresEdt
  fun revertResolution(files: List<VirtualFile>) {
    logRevert(files)
    changeModels(files) {
      dataHolder.removeFiles(files)
      observedModels.keys.removeAll(files.toSet())
    }
    // Resolve All Simple Conflicts can resolve the reverted changes again
    state.update { it.copy(autoResolve = it.autoResolve.allowingRunAgain()) }
  }

  /**
   * Resolves each change of the [files] that has a simple resolution, and publishes the result in [MergeConflictsState.autoResolve].
   * It publishes the result also for no file, and after an error or a cancellation.
   */
  suspend fun resolveSimpleConflicts(files: List<VirtualFile>) {
    val before = state.updateAndGet { it.copy(autoResolve = AutoResolveState.Running) }
    try {
      withProgressText(VcsBundle.message("multiple.file.merge.modal.progress.title.resolving.conflicts")) {
        reportSequentialProgress(files.size) { reporter ->
          for ([index, file] in files.withIndex()) {
            reporter.itemStep(VcsBundle.message("multiple.file.merge.modal.progress.resolving.file", index + 1, files.size)) {
              val mergeModel = prepareMergeModel(file) ?: return@itemStep
              edtWriteAction {
                changeModels(listOf(file)) { mergeModel.resolveAllChangesAutomatically() }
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
      state.update { it.copy(autoResolve = createFinishedState(before, after, canRunAgain = isCancelled)) }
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
   * Accepts the [side] for each change of the merge models of the [files].
   */
  @RequiresEdt
  fun acceptSideForModels(side: Side, files: List<VirtualFile>) {
    changeModels(files) {
      files.forEach { dataHolder.getMergeConflictModel(it)?.acceptRevisionForSide(side) }
    }
  }

  /**
   * Returns the files that the merge viewer opens one after another.
   * It skips a file that the merge session cannot merge by its content.
   */
  @RequiresEdt
  fun getFilesToOpen(selectedFiles: List<VirtualFile>, comparator: Comparator<VirtualFile>): List<VirtualFile> {
    // 1. Selected files (sorted)
    val selected = selectedFiles.sortedWith(comparator)

    // 2. Unresolved files (sorted)
    val unresolved = getUnresolvedFiles().sortedWith(comparator)

    // 3. Resolved but not reviewed files (sorted)
    val resolvedNotReviewed = getResolvedFiles()
      .filter { !dataHolder.isFileReviewed(it) }
      .sortedWith(comparator)

    // Combine and remove duplicates while preserving the order
    return buildList {
      addAll(selected)
      addAll(unresolved)
      addAll(resolvedNotReviewed)
    }.distinct().filter(mergeSession::canMerge)
  }

  suspend fun mergeRequestBuilder(file: VirtualFile): MergeRequestBuilder {
    val mergeData = withContext(Dispatchers.IO) { mergeProvider.loadRevisions(file) }
    return MergeRequestBuilder(project, mergeProvider, mergeDialogCustomizer, file, mergeData)
  }

  /**
   * Returns the merge model of the [file], or null when the merge session cannot merge it by its content, its merge request
   * cannot be built, or the iterative resolution does not support it. Accept Yours/Theirs resolves a file without a merge model
   * through the merge session.
   */
  suspend fun prepareMergeModel(file: VirtualFile): MergeConflictModel? {
    if (!mergeSession.canMerge(file)) return null
    val request = mergeRequestBuilder(file).build().getOrNull() ?: return null
    return prepareMergeModel(file, request)
  }

  /**
   * Returns the merge model of the [file] for its merge [request], or null when the iterative resolution does not support it.
   */
  suspend fun prepareMergeModel(file: VirtualFile, request: MergeRequest): MergeConflictModel? {
    val mergeModel = dataHolder.prepareModelIfSupported(file, request) ?: return null
    withContext(Dispatchers.EDT) {
      if (observedModels.put(file, mergeModel) !== mergeModel) {
        // An operation of this model publishes its changes at its end. Publish here the changes from the merge viewer.
        mergeModel.addListener({ if (!isChangingModels) publishChanges(listOf(file)) }, mergeModel)
      }
      publishChanges(listOf(file))
    }
    return mergeModel
  }

  /**
   * Sorts the [files] of an Accept Yours/Theirs by the way that accepts their side. A text file that the iterative resolution
   * supports gets a merge model. A binary file, a file that cannot be merged by its content, and any other file get none.
   */
  suspend fun prepareSideAcceptance(files: List<VirtualFile>): SideAcceptance {
    val filesWithModel = mutableListOf<VirtualFile>()
    val filesWithoutModel = mutableListOf<VirtualFile>()
    for (file in files) {
      val mergeModel = if (mergeProvider.isBinary(file)) null else prepareMergeModel(file)
      if (mergeModel != null) {
        filesWithModel.add(file)
      }
      else {
        filesWithoutModel.add(file)
      }
    }
    return SideAcceptance(filesWithModel, filesWithoutModel)
  }

  /**
   * Accepts the [side] for [files] without a merge model, and marks them processed.
   */
  suspend fun acceptSide(side: Side, files: List<VirtualFile>) {
    // A MergeSessionEx runs a VCS command. Any other session gets the content of the side.
    when (val session = mergeSession) {
      is MergeSessionEx -> acceptSideWithSession(session, side, files)
      else -> acceptSideViaContent(side, files)
    }
  }

  private fun acceptSideWithSession(session: MergeSessionEx, side: Side, files: List<VirtualFile>) {
    val resolution = side.toMergeResolution()
    session.acceptFilesRevisions(files, resolution)
    for (file in files) {
      checkMarkModifiedProject(project, file)
    }

    markFilesProcessed(files, resolution)
  }

  private suspend fun acceptSideViaContent(side: Side, files: List<VirtualFile>) {
    val resolution = side.toMergeResolution()
    for (file in files) {
      val data = mergeProvider.loadRevisions(file)
      withContext(Dispatchers.EDT) {
        writeSideContent(file, side, data)
      }
      checkMarkModifiedProject(project, file)
      markFilesProcessed(listOf(file), resolution)
    }
  }

  @RequiresEdt
  private fun writeSideContent(file: VirtualFile, side: Side, data: MergeData) {
    if (!DiffUtil.makeWritable(project, file)) {
      throw IOException(UIBundle.message("file.is.read.only.message.text", file.presentableUrl))
    }

    writeCommandAction(project).withName(side.acceptCommandName).run<Exception> {
      file.setBinaryContent(side.select(data.CURRENT, data.LAST))
    }
  }

  // Under the hood this is calling [com.intellij.dvcs.repo.VcsRepositoryManager.getRepositoryForRoot(com.intellij.openapi.vfs.VirtualFile)]
  // that needs to be done in a background thread
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun markFilesProcessed(files: List<VirtualFile>, resolution: MergeSession.Resolution) {
    unprocessedFiles.removeAll(files.toSet())
    mergeSession.conflictResolvedForFiles(files, resolution)
    processedFiles.addAll(files)
    state.update { current -> current.copy(files = current.files.map { if (it.file in files) it.copy(isProcessed = true) else it }) }

    VcsDirtyScopeManager.getInstance(project).filesDirty(files, emptyList())
  }

  /**
   * Saves each resolved file and marks it processed. A file that stays unsaved stays unprocessed.
   */
  suspend fun applyResolvedFiles() {
    val resolvedFiles = withContext(Dispatchers.EDT) { dataHolder.getResolvedFilesAndModels() }
    resolvedFiles.forEach { [file, mergeModel] ->
      if (!edtWriteAction { saveDocument(file) }) return@forEach
      checkMarkModifiedProject(project, file)
      markFilesProcessed(listOf(file), mergeModel.chosenSide.toMergeResolution())
    }
  }

  /**
   * Records the [result] of the merge viewer for the [file].
   * Returns the resolution to mark the file processed with, or null when the file stays unprocessed.
   */
  @RequiresEdt
  fun applyViewerResult(file: VirtualFile, result: MergeResult): MergeSession.Resolution? {
    dataHolder.getMergeConflictModel(file)?.apply {
      markReviewed()
      chosenSide = when (result) {
        MergeResult.LEFT -> Side.LEFT
        MergeResult.RIGHT -> Side.RIGHT
        MergeResult.CANCEL -> chosenSide // no-op, keep the last chosen
        MergeResult.RESOLVED -> null
      }
    }
    publishChanges(listOf(file))
    if (result == MergeResult.CANCEL) return null

    // applyResolvedFiles saves and marks an iteratively resolved file
    if (dataHolder.isFileResolved(file) || !runWriteAction { saveDocument(file) }) return null
    checkMarkModifiedProject(project, file)
    return getSessionResolution(result)
  }

  /**
   * Runs [change] on the merge models of the [files], and publishes their changes once at its end.
   * A bulk change of a merge model sends an event for each change, so the listeners skip the events of [change].
   */
  @RequiresEdt
  private fun <T> changeModels(files: Collection<VirtualFile>, change: () -> T): T {
    isChangingModels = true
    try {
      return change()
    }
    finally {
      isChangingModels = false
      publishChanges(files)
    }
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
    for (file in unprocessedFiles) {
      val document = fileDocumentManager.getCachedDocument(file) ?: continue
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

internal class MergeRequestBuilder(
  private val project: Project,
  private val mergeProvider: MergeProvider,
  private val mergeDialogCustomizer: MergeDialogCustomizer,
  private val file: VirtualFile,
  private val mergeData: MergeData,
) {
  private var title: @NlsContexts.DialogTitle String? = null
  private var contentTitles: List<@NlsContexts.Label String?> = listOf(null, null, null)
  private var titleCustomizers: MergeDialogCustomizer.DiffEditorTitleCustomizerList? = null
  private var callback: ((MergeResult) -> Unit)? = null

  fun withTitles() = apply {
    val filePath = VcsUtil.getFilePath(file)
    title = tryCompute { mergeDialogCustomizer.getMergeWindowTitle(file) }
    contentTitles = listOf(
      tryCompute { mergeDialogCustomizer.getLeftPanelTitle(file) },
      tryCompute { mergeDialogCustomizer.getCenterPanelTitle(file) },
      tryCompute { mergeDialogCustomizer.getRightPanelTitle(file, mergeData.LAST_REVISION_NUMBER) }
    )
    titleCustomizers = tryCompute { mergeDialogCustomizer.getTitleCustomizerList(filePath) }
                       ?: MergeDialogCustomizer.DEFAULT_CUSTOMIZER_LIST
  }

  fun withCallback(cb: (MergeResult) -> Unit) = apply { callback = cb }

  fun build(requestFactory: DiffRequestFactory = DiffRequestFactory.getInstance()): Result<MergeRequest> {
    val byteContents = listOf(mergeData.CURRENT, mergeData.ORIGINAL, mergeData.LAST)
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
      return Result.failure(e)
    }

    MergeUtils.putRevisionInfos(request, mergeData)
    titleCustomizers?.run {
      DiffUtil.addTitleCustomizers(request, listOf(leftTitleCustomizer, centerTitleCustomizer, rightTitleCustomizer))
    }
    return Result.success(request)
  }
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
