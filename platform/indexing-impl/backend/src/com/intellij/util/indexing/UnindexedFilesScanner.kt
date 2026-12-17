// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.FilesScanningTask
import com.intellij.openapi.project.InitialVfsRefreshService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.UnindexedFilesScannerExecutor
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.roots.impl.PushedFilePropertiesUpdater
import com.intellij.openapi.roots.impl.PushedFilePropertiesUpdaterImpl
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.UserDataHolderEx
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.impl.local.withPrefetchForRemoteRoots
import com.intellij.platform.diagnostic.telemetry.IJTracer
import com.intellij.platform.diagnostic.telemetry.Indexes
import com.intellij.platform.diagnostic.telemetry.TelemetryManager.Companion.getInstance
import com.intellij.platform.diagnostic.telemetry.helpers.use
import com.intellij.platform.diagnostic.telemetry.helpers.useWithScope
import com.intellij.platform.util.coroutines.forEachConcurrent
import com.intellij.util.gist.GistManager
import com.intellij.util.gist.GistManagerImpl
import com.intellij.util.indexing.FilesFilterScanningHandler.IdleFilesFilterScanningHandler
import com.intellij.util.indexing.FilesFilterScanningHandler.UpdatingFilesFilterScanningHandler
import com.intellij.util.indexing.IndexingProgressReporter.CheckPauseOnlyProgressIndicator
import com.intellij.util.indexing.UnindexedFilesScanner.Companion.SCANNING_DISPATCHER
import com.intellij.util.indexing.UnindexedFilesScanner.Companion.SCANNING_PARALLELISM
import com.intellij.util.indexing.dependencies.FileIndexingStamp
import com.intellij.util.indexing.dependencies.ProjectIndexingDependenciesService
import com.intellij.util.indexing.dependencies.ScanningRequestToken
import com.intellij.util.indexing.dependenciesCache.DependenciesIndexedStatusService
import com.intellij.util.indexing.dependenciesCache.DependenciesIndexedStatusService.StatusMark
import com.intellij.util.indexing.diagnostic.IndexDiagnosticDumper
import com.intellij.util.indexing.diagnostic.ProjectScanningHistory
import com.intellij.util.indexing.diagnostic.ProjectScanningHistoryImpl
import com.intellij.util.indexing.diagnostic.ScanningStatistics
import com.intellij.util.indexing.diagnostic.ScanningType
import com.intellij.util.indexing.diagnostic.dto.JsonScanningStatistics
import com.intellij.util.indexing.roots.IndexableFileScanner
import com.intellij.util.indexing.roots.IndexableFileScanner.ScanSession
import com.intellij.util.indexing.roots.IndexableFilesDeduplicateFilter
import com.intellij.util.indexing.roots.IndexableFilesIterator
import com.intellij.util.indexing.roots.kind.IndexableSetOrigin
import com.intellij.util.indexing.roots.kind.SdkOrigin
import com.intellij.util.indexing.roots.origin.CustomKindEntityOrigin
import com.intellij.util.indexing.roots.origin.GenericContentEntityOrigin
import io.opentelemetry.api.trace.Span
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.io.Closeable
import java.time.Instant
import java.util.concurrent.Future
import java.util.function.BiPredicate
import kotlin.coroutines.coroutineContext

@ApiStatus.Internal
sealed interface ScanningParameters

internal object CancelledScanning : ScanningParameters

@ApiStatus.Internal
class ScanningIterators(
  internal val indexingReason: String,
  internal val predefinedIndexableFilesIterators: List<IndexableFilesIterator>? = null,
  internal val mark: StatusMark? = null,
  internal val scanningType: ScanningType = if (predefinedIndexableFilesIterators == null) ScanningType.FULL else ScanningType.PARTIAL,
) : ScanningParameters {

  init {
    UnindexedFilesScanner.LOG.assertTrue(this.predefinedIndexableFilesIterators == null || !predefinedIndexableFilesIterators.isEmpty())
  }

  internal fun isFullIndexUpdate(): Boolean {
    return predefinedIndexableFilesIterators == null
  }
}

/**
 * A task in [UnindexedFilesScannerExecutor]: (re-)scan files to index.
 * Typical usage is `UnindexedFilesScanner(...).queue()` -- submits the `UnindexedFilesScanner` as a task into a shared
 * [UnindexedFilesScannerExecutor], don't wait, return a [Future] to control async execution.
 *
 * By default, files to scan are defined in [FileBasedIndexImpl.getIndexableFilesProviders] (=project's indexable files), but
 * could be overriden with [ScanningParameters], see [ScanningIterators.predefinedIndexableFilesIterators].
 *
 * [com.intellij.openapi.roots.impl.FilePropertyPusher]s are applied to the scanned files, before enqueueing them into
 * [PerProjectIndexingQueue]
 *
 * Scanning is done in [SCANNING_PARALLELISM] parallel workers, on [SCANNING_DISPATCHER].
 *
 * BEWARE: Scanner implements [Closeable], but usually it doesn't need try-with-resources, because [close] actually called async,
 * while processed by [UnindexedFilesScannerExecutor]. The only case there [close] should be called explicitly is when the scanner
 * object is created, but does NOT [queue]-ed.
 * MAYBE RC: drop Closeable, just leave [close] method? -- avoids 'Closeable without try-w-resources' inspection warnings
 */
@ApiStatus.Internal
class UnindexedFilesScanner(
  private val project: Project,
  private val onProjectOpen: Boolean,
  isIndexingFilesFilterUpToDate: Boolean,
  private val startCondition: Future<*>?,
  private val shouldHideProgressInSmartMode: Boolean? = null,
  private val forceReindexingTrigger: BiPredicate<IndexedFile, FileIndexingStamp>? = null,
  private val forceCheckingForOutdatedIndexesUsingFileModCount: Boolean = false,
  val scanningParameters: Deferred<ScanningParameters>,
) : FilesScanningTask, Closeable {

  enum class TestMode {
    PUSHING, PUSHING_AND_SCANNING
  }

  private val fileBasedIndex = FileBasedIndex.getInstance() as FileBasedIndexImpl
  private val filterHandler: FilesFilterScanningHandler
  private val taskToken = project.getService(ProjectIndexingDependenciesService::class.java).newIncompleteTaskToken()
  private lateinit var scanningHistory: ProjectScanningHistoryImpl

  constructor(project: Project, scanningParameters: Deferred<ScanningParameters>)
    : this(project = project,
           onProjectOpen = false,
           isIndexingFilesFilterUpToDate = false,
           startCondition = null,
           scanningParameters = scanningParameters)

  constructor(
    project: Project,
    indexingReason: String,
    shouldHideProgressInSmartMode: Boolean?,
  ) : this(project = project,
           onProjectOpen = false,
           isIndexingFilesFilterUpToDate = false,
           startCondition = null,
           shouldHideProgressInSmartMode = shouldHideProgressInSmartMode,
           forceReindexingTrigger = null,
           scanningParameters = CompletableDeferred(ScanningIterators(indexingReason)))

  constructor(project: Project, indexingReason: String)
    : this(project, CompletableDeferred(ScanningIterators(indexingReason)))

  constructor(
    project: Project,
    predefinedIndexableFilesIterators: List<IndexableFilesIterator>?,
    indexingReason: String,
  ) : this(project, CompletableDeferred(ScanningIterators(indexingReason, predefinedIndexableFilesIterators)))

  @TestOnly
  constructor(project: Project)
    : this(project, CompletableDeferred(ScanningIterators("<unknown>")))

  init {
    val filterHolder = fileBasedIndex.indexableFilesFilterHolder
    filterHandler = if (isIndexingFilesFilterUpToDate) IdleFilesFilterScanningHandler()
    else UpdatingFilesFilterScanningHandler(filterHolder)
  }

  private fun prepareLogMessage(message: String) = "[${project.locationHash}] $message"
  private fun logInfo(message: String) = LOG.info(prepareLogMessage(message))

  private fun defaultHideProgressInSmartModeStrategy(): Boolean {
    return Registry.`is`("scanning.hide.progress.in.smart.mode", true) &&
           project.getUserData(FIRST_SCANNING_REQUESTED) == FirstScanningState.REQUESTED
  }

  fun shouldHideProgressInSmartMode(): Boolean {
    return shouldHideProgressInSmartMode ?: defaultHideProgressInSmartModeStrategy()
  }

  /**
   * We may not have information about whether it's a full update or not, in which case we return null
   */
  override fun isFullIndexUpdate(): Boolean? {
    val parameters = scanningParameters.getCompletedSafe() ?: return null
    return parameters is ScanningIterators && parameters.isFullIndexUpdate()
  }

  internal suspend fun getScanningParameters(): ScanningParameters {
    return scanningParameters.await()
  }

  /**
   * Resets every index with the [RebuildStatus.REQUIRES_REBUILD] status to [RebuildStatus.OK] and clears its data.
   *
   * A rebuild request is application-wide, so a full scan must run this step even when the project does not scan files.
   * Otherwise, the index keeps the `REQUIRES_REBUILD` status, and every read of the index from this project fails.
   */
  internal fun clearIndicesIfNecessary() {
    if (fileBasedIndex.registeredIndexes == null) {
      // indexes are not loaded, so there is no index status to reset
      return
    }
    fileBasedIndex.clearIndicesIfNecessary()
  }

  fun tryMergeWith(oldTask: FilesScanningTask, mergeScope: CoroutineScope): UnindexedFilesScanner {
    oldTask as UnindexedFilesScanner

    LOG.assertTrue(project == oldTask.project)

    val mergedParameters = mergeScope.async {
      val parameters = scanningParameters.await()
      val oldParameters = oldTask.scanningParameters.await()

      if (parameters is CancelledScanning) return@async oldParameters
      if (oldParameters is CancelledScanning) return@async parameters

      parameters as ScanningIterators
      oldParameters as ScanningIterators

      val reason = if (oldParameters.isFullIndexUpdate()) {
        oldParameters.indexingReason
      }
      else if (parameters.isFullIndexUpdate()) {
        parameters.indexingReason
      }
      else {
        "Merged " + parameters.indexingReason.removePrefix("Merged ") +
        " with " + oldParameters.indexingReason.removePrefix("Merged ")
      }

      LOG.debug("Merged $this task")

      ScanningIterators(
        reason,
        mergeIterators(parameters.predefinedIndexableFilesIterators, oldParameters.predefinedIndexableFilesIterators),
        StatusMark.mergeStatus(parameters.mark, oldParameters.mark),
        ScanningType.merge(parameters.scanningType, oldParameters.scanningType),
      )
    }

    LOG.assertTrue(!(startCondition != null && oldTask.startCondition != null), "Merge of two start conditions is not implemented")
    val mergedHideProgress = if (shouldHideProgressInSmartMode == null) {
      oldTask.shouldHideProgressInSmartMode
    }
    else if (oldTask.shouldHideProgressInSmartMode != null) {
      (shouldHideProgressInSmartMode && oldTask.shouldHideProgressInSmartMode)
    }
    else {
      shouldHideProgressInSmartMode
    }

    val triggerA = forceReindexingTrigger
    val triggerB = oldTask.forceReindexingTrigger

    val mergedPredicate = if (triggerA == null && triggerB == null) {
      null
    }
    else {
      BiPredicate { f: IndexedFile, stamp: FileIndexingStamp ->
        (triggerA != null && triggerA.test(f, stamp)) ||
        (triggerB != null && triggerB.test(f, stamp))
      }
    }
    return UnindexedFilesScanner(
      project,
      onProjectOpen = false,
      isIndexingFilesFilterUpToDate = false,
      startCondition = startCondition ?: oldTask.startCondition,
      shouldHideProgressInSmartMode = mergedHideProgress,
      forceReindexingTrigger = mergedPredicate,
      forceCheckingForOutdatedIndexesUsingFileModCount = forceCheckingForOutdatedIndexesUsingFileModCount || oldTask.forceCheckingForOutdatedIndexesUsingFileModCount,
      scanningParameters = mergedParameters,
    )
  }

  private fun scan(
    indicator: CheckPauseOnlyProgressIndicator,
    progressReporter: IndexingProgressReporter,
    markRef: Ref<StatusMark>,
    scanningIterators: ScanningIterators,
  ) {
    val orderedProviders: List<IndexableFilesIterator> = getIndexableFilesIterators(markRef, scanningIterators)

    markStage(ProjectScanningHistoryImpl.Stage.CollectingIndexableFiles) {
      val projectIndexingDependenciesService = project.getService(ProjectIndexingDependenciesService::class.java)
      val scanningRequest =
        if (onProjectOpen) projectIndexingDependenciesService.newScanningTokenOnProjectOpen(forceCheckingForOutdatedIndexesUsingFileModCount)
        else projectIndexingDependenciesService.newScanningToken()

      try {
        ScanningSession(project, scanningHistory, forceReindexingTrigger, filterHandler, indicator, progressReporter, scanningRequest)
          .collectIndexableFilesConcurrently(orderedProviders)
      }
      finally {
        project.getServiceIfCreated(ProjectIndexingDependenciesService::class.java)
          ?.completeToken(scanningRequest, scanningIterators.isFullIndexUpdate())
      }
    }

    logInfo(getLogScanningCompletedStageMessage())
  }

  private fun getIndexableFilesIterators(markRef: Ref<StatusMark>, scanningIterators: ScanningIterators) =
    markStage(ProjectScanningHistoryImpl.Stage.CreatingIterators) {
      val predefinedIndexableFilesIterators = scanningIterators.predefinedIndexableFilesIterators
      if (predefinedIndexableFilesIterators == null) {
        val pair = collectProviders(project, fileBasedIndex)
        markRef.set(pair.second)
        pair.first
      }
      else {
        predefinedIndexableFilesIterators
      }
    }

  internal suspend fun applyDelayedPushOperations(scanningHistory: ProjectScanningHistoryImpl) {
    this.scanningHistory = scanningHistory
    markStageSus(ProjectScanningHistoryImpl.Stage.DelayedPushProperties) {
      val pusher = PushedFilePropertiesUpdater.getInstance(project)
      if (pusher is PushedFilePropertiesUpdaterImpl) {
        pusher.performDelayedPushTasks()
      }
    }
  }

  @TestOnly
  fun getIndexingReasonBlocking(): String? {
    return if (canReadScanningParameters()) {
      val parameters = getScanningParametersBlocking()
      if (parameters is ScanningIterators) {
        parameters.indexingReason
      }
      else {
        null
      }
    }
    else {
      null
    }
  }

  @TestOnly
  fun getPredefinedIndexableFileIteratorsBlocking(): List<IndexableFilesIterator>? {
    return if (canReadScanningParameters()) {
      val parameters = getScanningParametersBlocking()
      if (parameters is ScanningIterators) {
        parameters.predefinedIndexableFilesIterators
      }
      else {
        null
      }
    }
    else {
      null
    }
  }

  @TestOnly
  fun getScanningTypeBlocking(): ScanningType? {
    return if (canReadScanningParameters()) {
      val parameters = getScanningParametersBlocking()
      if (parameters is ScanningIterators) {
        parameters.scanningType
      }
      else {
        null
      }
    }
    else {
      null
    }
  }

  @TestOnly
  private fun canReadScanningParameters(): Boolean {
    // If we use runBlockingMaybeCancellable right away, it can lead to a deadlock
    return scanningParameters.isCompleted || !ApplicationManager.getApplication().isWriteAccessAllowed
  }

  @TestOnly
  private fun getScanningParametersBlocking(): ScanningParameters {
    return runBlockingMaybeCancellable { scanningParameters.await() }
  }

  private fun tryGetPredefinedIndexableFileIterators(): List<IndexableFilesIterator>? {
    val scanningIterators = scanningParameters.getCompletedSafe() ?: return null
    if (scanningIterators !is ScanningIterators) return null
    return scanningIterators.predefinedIndexableFilesIterators
  }

  private fun scanAndUpdateUnindexedFiles(
    indicator: CheckPauseOnlyProgressIndicator,
    progressReporter: IndexingProgressReporter,
    markRef: Ref<StatusMark>,
    scanningIterators: ScanningIterators,
  ) {
    try {
      if (!IndexInfrastructure.hasIndices()) {
        scanningHistory.setWasCancelled("'idea.skip.indices.initialization' flag is set")
        return
      }
      scanUnindexedFiles(indicator, progressReporter, markRef, scanningIterators)
    }
    finally {
      (project as UserDataHolderEx).replace(FIRST_SCANNING_REQUESTED, FirstScanningState.REQUESTED, FirstScanningState.PERFORMED)
    }
  }

  private fun scanUnindexedFiles(
    indicator: CheckPauseOnlyProgressIndicator,
    progressReporter: IndexingProgressReporter,
    markRef: Ref<StatusMark>,
    scanningIterators: ScanningIterators,
  ) {
    logInfo("Started scanning for indexing of [" + project.name + "]. Reason: " + scanningIterators.indexingReason)

    progressReporter.setText(IndexingBundle.message("progress.indexing.scanning"))

    if (scanningIterators.isFullIndexUpdate()) {
      fileBasedIndex.clearIndicesIfNecessary()
    }

    scan(indicator, progressReporter, markRef, scanningIterators)

    // the full VFS refresh makes sense only after it's loaded, i.e., after scanning files to index is finished
    val service = project.getService(InitialVfsRefreshService::class.java)
    if (ApplicationManager.getApplication().isCommandLine && !CoreProgressManager.shouldKeepTasksAsynchronousInHeadlessMode()) {
      service.runInitialVfsRefresh()
    }
    else {
      service.scheduleInitialVfsRefresh()
    }
  }

  internal class ScanningSession(
    private val project: Project,
    private val scanningHistory: ProjectScanningHistoryImpl,
    private val forceReindexingTrigger: BiPredicate<IndexedFile, FileIndexingStamp>?,
    private val filterHandler: FilesFilterScanningHandler,
    private val indicator: CheckPauseOnlyProgressIndicator,
    private val progressReporter: IndexingProgressReporter,
    private val scanningRequest: ScanningRequestToken,
  ) {

    fun collectIndexableFilesConcurrently(providers: List<IndexableFilesIterator>) {
      if (providers.isEmpty()) {
        return
      }

      val sessions =
        IndexableFileScanner.EP_NAME.extensionList.map { scanner: IndexableFileScanner -> scanner.startSession(project) }

      val indexableFilesDeduplicateFilter = IndexableFilesDeduplicateFilter.create()

      LOG.info("Scanning of [" + project.name + "] uses " + UnindexedFilesUpdater.getNumberOfScanningThreads() + " scanning threads")
      progressReporter.setText(IndexingBundle.message("progress.indexing.scanning"))
      progressReporter.setSubTasksCount(providers.size)

      val sharedExplanationLogger = IndexingReasonExplanationLogger()
      /**
       * Always scan `ModuleIndexableFilesIteratorImpl` before `GenericContentEntityIteratorImpl` and `CustomKindEntityIteratorImpl`.
       * The reason is that inside `SingleProviderIterator` we call `FilePropertyPusher`s
       * only if the provider's `origin` is an instance of `ModuleContentOrigin`.
       * If we first scan a file via a generic content or a custom kind iterator, then the pushers will not be applied, and we will have
       * added it to `indexableFilesDeduplicateFilter` already.
       * By the time we scan it again via `ModuleIndexableFilesIterator` the file will be ignored
       * because of `indexableFilesDeduplicateFilter`, and therefore the `FilePropertyPusher`s will not run for that file.
       */
      val (lateProviders, otherProviders) = providers.partition { provider ->
        provider.origin is GenericContentEntityOrigin || provider.origin is CustomKindEntityOrigin
      }

      withPrefetchForRemoteRoots(otherProviders.toRoots(project)) {
        collectIndexableFilesConcurrently(otherProviders, sessions, indexableFilesDeduplicateFilter, sharedExplanationLogger)
      }

      withPrefetchForRemoteRoots(lateProviders.toRoots(project)) {
        collectIndexableFilesConcurrently(lateProviders, sessions, indexableFilesDeduplicateFilter, sharedExplanationLogger)
      }
    }

    private fun collectIndexableFilesConcurrently(
      providers: List<IndexableFilesIterator>,
      sessions: List<ScanSession>,
      indexableFilesDeduplicateFilter: IndexableFilesDeduplicateFilter,
      sharedExplanationLogger: IndexingReasonExplanationLogger,
    ) {
      runBlockingCancellable {
        tracer.spanBuilder("runBlocking in scanning").useWithScope(context = SCANNING_DISPATCHER) {
          providers.forEachConcurrent(SCANNING_PARALLELISM) { provider ->
            try {
              tracer.spanBuilder("Scanning of ${provider.debugName}").useWithScope {
                scanSingleProvider(provider, sessions, indexableFilesDeduplicateFilter, sharedExplanationLogger)
              }
            }
            catch (t: Throwable) {
              @Suppress("ControlFlowExceptionManualRethrow")
              if (t is CancellationException) throw t
              if (t is ControlFlowException) {
                LOG.warn("Unexpected exception during scanning: ${t.message}")
              }
              else {
                LOG.error("Unexpected exception during scanning (ignored)", t)
              }
            }
          }
        }
      }
    }

    private fun List<IndexableFilesIterator>.toRoots(project: Project): List<VirtualFile> {
      return flatMap { it.getRootUrls(project) }.mapNotNull { url ->
        try {
          val vf = com.intellij.openapi.vfs.VirtualFileManager.getInstance().findFileByUrl(url) ?: return@mapNotNull null
          val localFile = com.intellij.openapi.vfs.VfsUtil.getLocalFile(vf)
          if (localFile.isDirectory) localFile else localFile.parent
        }
        catch (_: Exception) {
          null
        }
      }
    }

    private suspend fun scanSingleProvider(
      provider: IndexableFilesIterator,
      sessions: List<ScanSession>,
      indexableFilesDeduplicateFilter: IndexableFilesDeduplicateFilter,
      sharedExplanationLogger: IndexingReasonExplanationLogger,
    ) {
      val scanningStatistics = ScanningStatistics(provider.debugName)
      scanningStatistics.setProviderRoots(provider, project)
      val origin = provider.origin

      val fileScannerVisitors = sessions.mapNotNull { s: ScanSession -> s.createVisitor(origin) }
      val thisProviderDeduplicateFilter =
        IndexableFilesDeduplicateFilter.createDelegatingTo(indexableFilesDeduplicateFilter)

      val providerScanningStartTime = System.nanoTime()
      try {
        progressReporter.getSubTaskReporter().use { subTaskReporter ->
          subTaskReporter.setText(provider.rootsScanningProgressText)
          val files: ArrayDeque<VirtualFile> = tracer.spanBuilder("Getting files to scan").use {
            getFilesToScan(fileScannerVisitors, scanningStatistics, provider, thisProviderDeduplicateFilter)
          }
          PushedFilePropertiesUpdaterImpl.finishVisitors(fileScannerVisitors)
          tracer.spanBuilder("Scanning gathered files").useWithScope { span ->
            scanFiles(provider, scanningStatistics, sharedExplanationLogger, files, span)
          }
        }
      }
      // A plugin's code (e.g. an index input filter) may throw an Error -- NoClassDefFoundError.
      // Such an Error must not escape and cancel the scanning of _all_ the other providers.
      catch (e: Throwable) {
        scanningRequest.markUnsuccessful()

        // Some code doesn't care if we are inside a non-cancellable section, or in a coroutine.
        // E.g., ComponentManagerImpl.doGetService does `throw new PCE("out-of-thin")`.
        // Handle all these PCE and CE as a valid cancellation.
        if (coroutineContext.isActive && (e is ProcessCanceledException || e is CancellationException)) {
          coroutineContext.cancel()
        }
        checkCanceled()

        // CollectingIterator should skip failing files by itself. But if provider.iterateFiles cannot iterate files and throws exception,
        // we want to ignore the whole origin and let other origins complete normally.
        LOG.error("Error while scanning files of ${provider.debugName}. To reindex files under this origin IDE has to be restarted", e)
      }
      finally {
        scanningStatistics.totalOneThreadTimeWithPauses = System.nanoTime() - providerScanningStartTime
        scanningStatistics.numberOfSkippedFiles = thisProviderDeduplicateFilter.numberOfSkippedFiles
        scanningHistory.addScanningStatistics(scanningStatistics)
      }
    }

    private suspend fun scanFiles(
      provider: IndexableFilesIterator,
      scanningStatistics: ScanningStatistics,
      sharedExplanationLogger: IndexingReasonExplanationLogger,
      files: ArrayDeque<VirtualFile>,
      span: Span,
    ) {
      val indexingQueue = project.getService(PerProjectIndexingQueue::class.java)
      scanningStatistics.startFileChecking()
      try {
        outerWhile@ while (files.isNotEmpty()) {
          indicator.suspendIfPaused()

          val finder =
            if (ourTestMode == TestMode.PUSHING) null
            else UnindexedFilesFinder(project, sharedExplanationLogger, forceReindexingTrigger, scanningRequest)
          val pushingUtil = PushingUtil(project, provider)
          if (!pushingUtil.mayBeUsed()) {
            LOG.warn("Iterator based on $provider can't be used.")
            return
          }

          innerWhile@ while (files.isNotEmpty()) {
            if (indicator.isPaused()) break@innerWhile
            val file = files.removeFirst()
            try {
              if (file.isValid) {
                if (file is VirtualFileWithId) {
                  filterHandler.addFileId(project, file.id)
                }
                pushingUtil.applyPushers(file)
                val status = finder?.getFileStatus(file)
                if (status != null) {
                  if (status.shouldIndex && ourTestMode == null) {
                    indexingQueue.addFile(file, scanningHistory.scanningSessionId)
                  }
                  scanningStatistics.addStatus(file, status, project)
                }
              }
            }
            catch (e: Throwable) {
              if (e is CancellationException || e is ControlFlowException) {
                //Cancellation is not a failure: the read action is restarted (ReadAction.CannotReadException is a PCE), so the
                // file must stay in the queue to be scanned again.
                files.addFirst(file)
                throw e
              }

              // A plugin's code invoked from getFileStatus()/applyPushers() may throw an Error -- e.g. a broken
              // index input filter throwing NoClassDefFoundError for every file. Skip the file, keep scanning the rest,
              // and make sure the incomplete result is not mistaken for a complete one
              scanningRequest.markUnsuccessful()
              LOG.error("Error while scanning ${file.presentableUrl}\n" +
                        "To reindex this file IDE has to be restarted", e)
            }
          }
        }
      }
      finally {
        scanningStatistics.tryFinishFilesChecking()
      }
    }

    private fun getFilesToScan(
      fileScannerVisitors: List<IndexableFileScanner.IndexableFileVisitor>,
      scanningStatistics: ScanningStatistics,
      provider: IndexableFilesIterator,
      thisProviderDeduplicateFilter: IndexableFilesDeduplicateFilter,
    ): ArrayDeque<VirtualFile> {
      val files: ArrayDeque<VirtualFile> = ArrayDeque(1024)
      val singleProviderIteratorFactory = ContentIterator { fileOrDir: VirtualFile ->
        // we apply scanners here, because scanners may mark directory as excluded, and we should skip excluded subtrees
        // (e.g., JSDetectingProjectFileScanner.startSession will exclude "node_modules" directories during scanning)
        PushedFilePropertiesUpdaterImpl.applyScannersToFile(fileOrDir, fileScannerVisitors)
        files.add(fileOrDir)
      }

      scanningStatistics.startVfsIterationAndScanningApplication()
      try {
        provider.iterateFiles(project, singleProviderIteratorFactory, thisProviderDeduplicateFilter)
      }
      finally {
        scanningStatistics.tryFinishVfsIterationAndScanningApplication()
      }
      return files
    }
  }

  internal fun perform(
    indicator: CheckPauseOnlyProgressIndicator,
    progressReporter: IndexingProgressReporter,
    scanningHistory: ProjectScanningHistoryImpl,
    scanningParameters: ScanningIterators,
  ) {
    getInstance().getTracer(Indexes).spanBuilder("UnindexedFilesScanner.perform").use {
      try {
        this.scanningHistory = scanningHistory
        filterHandler.scanningStarted(project, scanningParameters.isFullIndexUpdate())
        prepareScanningHistoryAndRun(indicator) {
          waitForPreconditions()
          val markRef = Ref<StatusMark>()
          var successfullyFinished = false
          try {
            (GistManager.getInstance() as GistManagerImpl).runWithMergingDependentCacheInvalidations {
              scanAndUpdateUnindexedFiles(indicator, progressReporter, markRef, scanningParameters)
            }
            successfullyFinished = true
          }
          finally {
            if (DependenciesIndexedStatusService.shouldBeUsed() && IndexInfrastructure.hasIndices()) {
              DependenciesIndexedStatusService.getInstance(project).indexingFinished(successfullyFinished, markRef.get())
            }
          }
        }
      }
      finally {
        filterHandler.scanningCompleted(project)
      }
    }
  }

  private fun prepareScanningHistoryAndRun(indicator: CheckPauseOnlyProgressIndicator, block: () -> Unit) {
    indicator.onPausedStateChanged { paused: Boolean ->
      if (paused) {
        scanningHistory.suspendStages(Instant.now())
      }
      else {
        scanningHistory.stopSuspendingStages(Instant.now())
      }
    }

    val diagnosticDumper = IndexDiagnosticDumper.getInstance()
    diagnosticDumper.onScanningStarted(scanningHistory)
    try {
      getInstance().getTracer(Indexes).spanBuilder("InternalSpanForScanningDiagnostic").use {
        ProjectScanningHistoryImpl.startDumbModeBeginningTracking(project, scanningHistory)
        try {
          block()
        }
        finally {
          ProjectScanningHistoryImpl.finishDumbModeBeginningTracking(project)
        }
      }
    }
    catch (e: Throwable) {
      logInfo("Scanning is interrupted (scanning id=${scanningHistory.scanningSessionId}). ${e.message}")
      scanningHistory.setWasCancelled(e.message)
      throw e
    }
    finally {
      diagnosticDumper.onScanningFinished(scanningHistory)
    }
  }

  private fun waitForPreconditions() {
    fileBasedIndex.loadIndexes()
    fileBasedIndex.registeredIndexes.waitUntilAllIndicesAreInitialized() // wait until stale ids are deleted
    if (startCondition != null) { // wait until indexes for dirty files are cleared
      ProgressIndicatorUtils.awaitWithCheckCanceled(startCondition)
    }
    // Not sure that ensureUpToDate is really needed, but it wouldn't hurt to clear up queue not from EDT
    // It was added in this commit: 'Process vfs events asynchronously (IDEA-109525), first cut Maxim.Mossienko 13.11.16, 14:15'
    fileBasedIndex.changedFilesCollector.ensureUpToDate()
  }

  override fun toString(): String {
    val filesIterators = tryGetPredefinedIndexableFileIterators()
    val partialInfo = if (filesIterators != null) ", " + filesIterators.size + " iterators" else ""
    return "UnindexedFilesScanner[" + project.name + partialInfo + "]"
  }

  fun queue(): Future<ProjectScanningHistory> {
    @Suppress("UNCHECKED_CAST")
    return UnindexedFilesScannerExecutor.getInstance(project).submitTask(this) as Future<ProjectScanningHistory>
  }

  override fun close() {
    if (!project.isDisposed) {
      project.getServiceIfCreated(ProjectIndexingDependenciesService::class.java)?.completeToken(taskToken)
    }
  }

  // we declare separate method instead of `inline markStage` to make stacktraces more readable
  // and avoid warning about ProgressManager.checkCanceled() being called from suspend context
  private suspend fun <T> markStageSus(scanningStage: ProjectScanningHistoryImpl.Stage, block: suspend () -> T): T {
    checkCanceled()
    logInfo("scanning stage (scanning id=${scanningHistory.scanningSessionId}): $scanningStage")
    val scanningStageTime = Instant.now()
    try {
      scanningHistory.startStage(scanningStage, scanningStageTime)
      return block()
    }
    finally {
      scanningHistory.stopStage(scanningStage, scanningStageTime)
      checkCanceled()
    }
  }

  private fun <T> markStage(scanningStage: ProjectScanningHistoryImpl.Stage, block: () -> T): T {
    ProgressManager.checkCanceled()
    logInfo("scanning stage (scanning id=${scanningHistory.scanningSessionId}): $scanningStage")
    val scanningStageTime = Instant.now()
    try {
      scanningHistory.startStage(scanningStage, scanningStageTime)
      return block()
    }
    finally {
      scanningHistory.stopStage(scanningStage, scanningStageTime)
      ProgressManager.checkCanceled()
    }
  }

  private fun getLogScanningCompletedStageMessage(): String {
    val statistics = scanningHistory.scanningStatistics
    val numberOfScannedFiles = statistics.sumOf(JsonScanningStatistics::numberOfScannedFiles)
    val numberOfFilesForIndexing = statistics.sumOf(JsonScanningStatistics::numberOfFilesForIndexing)
    return "Scanning completed for [${scanningHistory.project.name}]. " +
           "Number of scanned files: $numberOfScannedFiles; number of files for indexing: $numberOfFilesForIndexing"
  }

  companion object {
    private val SCANNING_PARALLELISM = UnindexedFilesUpdater.getNumberOfScanningThreads()

    // We still have a lot of IO during scanning, so Default dispatcher might be not the best choice at the moment.
    // (this is my best guess, not confirmed by any experiment - you are welcome to experiment with dispatchers if you wish)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val SCANNING_DISPATCHER = Dispatchers.IO.limitedParallelism(SCANNING_PARALLELISM)

    @JvmField
    val LOG: Logger = Logger.getInstance(UnindexedFilesScanner::class.java)

    @JvmField
    @VisibleForTesting
    @Volatile
    var ourTestMode: TestMode? = null

    private fun mergeIterators(
      iterators: List<IndexableFilesIterator>?,
      otherIterators: List<IndexableFilesIterator>?,
    ): List<IndexableFilesIterator>? {
      if (iterators == null || otherIterators == null) return null
      val uniqueIterators: MutableMap<IndexableSetOrigin, IndexableFilesIterator> = LinkedHashMap()
      for (iterator in iterators) {
        uniqueIterators.putIfAbsent(iterator.origin, iterator)
      }
      for (iterator in otherIterators) {
        uniqueIterators.putIfAbsent(iterator.origin, iterator)
      }
      return ArrayList(uniqueIterators.values)
    }

    private fun collectProviders(project: Project, index: FileBasedIndexImpl): Pair<List<IndexableFilesIterator>, StatusMark?> {
      val cache = DependenciesIndexedStatusService.shouldBeUsed()
      val originalOrderedProviders: List<IndexableFilesIterator>
      var mark: StatusMark? = null
      if (cache) {
        DependenciesIndexedStatusService.getInstance(project).startCollectingStatus()
      }
      try {
        originalOrderedProviders = index.getIndexableFilesProviders(project)
      }
      finally {
        if (cache) {
          mark = DependenciesIndexedStatusService.getInstance(project).finishCollectingStatus()
        }
      }

      val orderedProviders: MutableList<IndexableFilesIterator> = ArrayList()
      originalOrderedProviders
        .filter { p: IndexableFilesIterator -> p.origin !is SdkOrigin }
        .toCollection(orderedProviders)

      originalOrderedProviders
        .filter { p: IndexableFilesIterator -> p.origin is SdkOrigin }
        .toCollection(orderedProviders)

      return Pair(orderedProviders, mark)
    }
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> Deferred<T>.getCompletedSafe(): T? {
  return try {
    getCompleted()
  }
  catch (_: IllegalStateException) {
    null
  }
}


private val tracer: IJTracer get() = getInstance().getTracer(Indexes)