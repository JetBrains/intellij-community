// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.openapi.application.readActionUndispatched
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.newvfs.impl.CachedFileType
import com.intellij.psi.search.FileTypeIndex
import com.intellij.util.SmartList
import com.intellij.util.indexing.IndexingFlag.cleanProcessingFlag
import com.intellij.util.indexing.IndexingFlag.isFileIndexed
import com.intellij.util.indexing.IndexingFlag.setFileIndexed
import com.intellij.util.indexing.dependencies.FileIndexingStamp
import com.intellij.util.indexing.dependencies.ScanningRequestToken
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.util.concurrent.Callable
import java.util.function.BiPredicate

@ApiStatus.Internal
class UnindexedFilesFinder(
  private val project: Project,
  private val explanationLogger: IndexingReasonExplanationLogger,
  private val forceReindexingTrigger: BiPredicate<in IndexedFile, in FileIndexingStamp>?,
  private val indexingRequest: ScanningRequestToken,
) {
  private val fileBasedIndex: FileBasedIndexImpl = FileBasedIndex.getInstance() as FileBasedIndexImpl
  private val fileTypeIndex: UpdatableIndex<FileType, Void, FileContent, *> = fileBasedIndex.getIndex(FileTypeIndex.NAME)
  private val stateProcessors: List<FileBasedIndexInfrastructureExtension.FileIndexingStatusProcessor> =
    FileBasedIndexInfrastructureExtension.EP_NAME.extensionList.mapNotNull { it.createFileIndexingStatusProcessor(project) }
  private val shouldProcessUpToDateFiles: Boolean = stateProcessors.any { it.shouldProcessUpToDateFiles() }

  /** The evaluation times of one file. A restart of the read action adds to the same times. */
  private class UnindexedFileEvaluationTimes {
    var timeProcessingUpToDateFiles: Long = 0
    var timeUpdatingContentLessIndexes: Long = 0
    var timeIndexingWithoutContentViaInfrastructureExtension: Long = 0
  }

  private class UnindexedFileStatusBuilder(
    val applicationMode: FileIndexingResult.ApplicationMode,
    val times: UnindexedFileEvaluationTimes = UnindexedFileEvaluationTimes(),
  ) {
    var shouldIndex: Boolean = false
    var indexesWereProvidedByInfrastructureExtension: Boolean = false
    var timeTotalEvaluation: Long = 0
    var indexInfrastructureExtensionInvalidated: Boolean = false
    var mayMarkFileIndexed: Boolean = true

    private var applierList: SmartList<SingleIndexValueApplier<*>>? = null
    private var removerList: SmartList<SingleIndexValueRemover>? = null
    private var unindexedStates: ArrayList<Pair<FileIndexingStateWithExplanation, ID<*, *>>>? = null

    val appliers: List<SingleIndexValueApplier<*>>
      get() = applierList ?: emptyList()

    val removers: List<SingleIndexValueRemover>
      get() = removerList ?: emptyList()

    fun addRemover(remover: SingleIndexValueRemover) {
      (removerList ?: SmartList<SingleIndexValueRemover>().also { removerList = it }).add(remover)
    }

    fun addApplier(applier: SingleIndexValueApplier<*>) {
      (applierList ?: SmartList<SingleIndexValueApplier<*>>().also { applierList = it }).add(applier)
    }

    fun addUnindexedState(state: FileIndexingStateWithExplanation, id: ID<*, *>) {
      (unindexedStates ?: ArrayList<Pair<FileIndexingStateWithExplanation, ID<*, *>>>().also { unindexedStates = it }).add(state to id)
    }

    fun build(): UnindexedFileStatus =
      UnindexedFileStatus(
        shouldIndex,
        indexesWereProvidedByInfrastructureExtension,
        times.timeProcessingUpToDateFiles,
        times.timeUpdatingContentLessIndexes,
        times.timeIndexingWithoutContentViaInfrastructureExtension,
        timeTotalEvaluation
      )

    fun explain(indexedFile: IndexedFileImpl, logger: IndexingReasonExplanationLogger) {
      if (shouldIndex) {
        logger.logFileIndexingReason(indexedFile, this::getIndexingReasonLogString)
      }
      else if (appliers.isNotEmpty() && removers.isNotEmpty()) {
        logger.logScannerAppliersAndRemoversForFile(indexedFile, this::getAppliersAndRemoversLogString)
      }
      else if (appliers.isNotEmpty()) {
        logger.logScannerAppliersOnlyForFile(indexedFile, this::getAppliersAndRemoversLogString)
      }
      else if (removers.isNotEmpty()) {
        logger.logScannerRemoversOnlyForFile(indexedFile, this::getAppliersAndRemoversLogString)
      }
    }

    fun hasAppliersOrRemovers(): Boolean =
      appliers.isNotEmpty() || removers.isNotEmpty()

    private fun getAppliersAndRemoversLogString(indexedFile: IndexedFile): String =
      "Scanner has updated file ${getLogString(indexedFile)} with appliers: $appliers and removers: $removers; "

    private fun getIndexingReasonLogString(indexedFile: IndexedFile): String = buildString {
      append("Scheduling indexing of ")
      append(getLogString(indexedFile))
      append(" by request of indexes: [")
      unindexedStates?.forEach { (state, id) ->
        append(id).append("->").append(state).append(",")
      }
      append("]. ")
      if (indexInfrastructureExtensionInvalidated) {
        append("because extension invalidated; ")
      }
      if (hasAppliersOrRemovers()) {
        append(getAppliersAndRemoversLogString(indexedFile))
      }
    }
  }

  suspend fun getFileStatus(file: VirtualFile): UnindexedFileStatus? {
    val statusTime = System.nanoTime()
    val status = evaluateFileStatus(file) ?: return null
    status.timeTotalEvaluation = System.nanoTime() - statusTime
    return status.build()
  }

  private suspend fun evaluateFileStatus(file: VirtualFile): UnindexedFileStatusBuilder? {
    if (!file.isValid || file !is VirtualFileWithId) {
      return null
    }
    val fastCheckStamp = indexingRequest.getFileIndexingStamp(file)
    val applicationMode = FileBasedIndexImpl.getContentIndependentIndexesApplicationMode()

    if (isFileIndexed(file, fastCheckStamp) && !shouldForceReindexing(file, fastCheckStamp)) {
      return UnindexedFileStatusBuilder(applicationMode)
    }

    val checker = CachedFileType.getFileTypeChangeChecker()
    val cachedFileType = file.fileType
    // snapshot after the file type detection, which can update the file mod count:
    // if file changes while being processed, we can detect this on the following scanning
    val indexingStamp = indexingRequest.getFileIndexingStamp(file)
    val times = UnindexedFileEvaluationTimes()
    return readActionUndispatched {
      if (project.isDisposed || !file.isValid) {
        return@readActionUndispatched null
      }
      val fileType = if (checker.get()) cachedFileType else null

      val fileStatusBuilder = UnindexedFileStatusBuilder(applicationMode, times)

      val indexedFile = IndexedFileImpl(file, fileType, project)
      val inputId = FileBasedIndex.getFileId(file)

      if (isFileIndexed(file, indexingStamp) && !shouldForceReindexing(indexedFile, indexingStamp)) {
        if (!invalidateUpToDateFileByInfrastructureExtensions(indexedFile, inputId, fileStatusBuilder)) {
          IndexingStamp.flushCache(inputId)
          return@readActionUndispatched fileStatusBuilder
        }
      }

      val fileTypeManager = FileTypeManagerEx.getInstanceEx()
      if (fileTypeManager !is FileTypeManagerImpl) {
        return@readActionUndispatched fileStatusBuilder
      }
      lateinit var finalization: Runnable
      fileTypeManager.freezeFileTypeTemporarilyWithProvidedValueIn(file, fileType) {
        var fileTypeIndexState: FileIndexingStateWithExplanation? = null
        val shouldCheckContentIndexes: Boolean
        if (!file.isDirectory && !fileBasedIndex.isTooLarge(file)) {
          fileTypeIndexState = fileBasedIndex.getIndexingState(indexedFile, fileTypeIndex, indexingStamp)
          if (fileTypeIndexState.isIndexedButOutdated) {
            if (FileBasedIndexEx.doTraceIndexUpdates()) {
              LOG.info("Scheduling full indexing of ${getLogString(indexedFile)} because file type index is outdated. " +
                       fileTypeIndexState.explanationAsString)
            }
            fileBasedIndex.dropNontrivialIndexedStates(inputId)
            fileStatusBuilder.shouldIndex = true
            shouldCheckContentIndexes = false
          }
          else {
            shouldCheckContentIndexes = true
          }
        }
        else {
          shouldCheckContentIndexes = false
        }
        val fileTypeIndexAlreadyUpToData = fileTypeIndexState != null && fileTypeIndexState.isUpToDate
        val appliedIndexes = HashSet(fileBasedIndex.getAppliedIndexes(inputId))
        val requiredIndexes = fileBasedIndex.getRequiredIndexes(indexedFile)

        // TODO - this non-cancelable section is just a precaution, it should be removed once we are sure
        //        the process is cancelled only when expected
        Cancellation.executeInNonCancelableSection {
          for (indexId in requiredIndexes) {
            appliedIndexes.remove(indexId)

            val needsFileContentLoading = fileBasedIndex.needsFileContentLoading(indexId)
            // this is the same: (shouldCheckContentIndexes && needsFileContentLoading) || !needsFileContentLoading
            val shouldCheckAgainstSingleIndex = !needsFileContentLoading || shouldCheckContentIndexes

            // if FileTypeIndex already checked, no need to check it twice
            if (shouldCheckAgainstSingleIndex && !(FileTypeIndex.NAME == indexId && fileTypeIndexAlreadyUpToData)) {
              val contentlessStartTime = if (needsFileContentLoading) -1 else System.nanoTime() // measure contentless indexes only
              try {
                applyOrScheduleRequiredIndex(indexId, fileStatusBuilder, indexedFile, inputId, indexingStamp)
              }
              finally {
                if (contentlessStartTime >= 0) {
                  fileStatusBuilder.times.timeUpdatingContentLessIndexes += System.nanoTime() - contentlessStartTime
                }
              }
            }
          }

          // remove unneeded data from indexes
          for (indexId in appliedIndexes) {
            removeIndexedValue(indexedFile, inputId, indexId, fileStatusBuilder)
          }

          if (!fileStatusBuilder.hasAppliersOrRemovers()) {
            finishGettingStatus(file, indexedFile, inputId, fileStatusBuilder, indexingStamp)
            finalization = EmptyRunnable.getInstance()
          }
          else {
            finalization = Runnable {
              val applyingStart = System.nanoTime()
              try {
                fileStatusBuilder.removers.forEach { it.remove() }
                fileStatusBuilder.appliers.forEach { it.apply() }
              }
              finally {
                fileStatusBuilder.times.timeUpdatingContentLessIndexes += System.nanoTime() - applyingStart
              }
              finishGettingStatus(file, indexedFile, inputId, fileStatusBuilder, indexingStamp)
            }
          }
        }
      }

      finalization.run()

      fileStatusBuilder.explain(indexedFile, explanationLogger)
      fileStatusBuilder
    }
  }

  /**
   * Returns whether an infrastructure extension invalidated an index of the up-to-date file.
   * The first invalidation clears the IndexingFlag of the file at once.
   * So a restart of the read action after an invalidation takes the full path and sees the outdated index.
   */
  private fun invalidateUpToDateFileByInfrastructureExtensions(
    indexedFile: IndexedFileImpl,
    inputId: Int,
    fileStatusBuilder: UnindexedFileStatusBuilder,
  ): Boolean {
    var wasInvalidated = false
    val ids = IndexingStamp.getNontrivialFileIndexedStates(inputId)
    for (processor in stateProcessors) {
      for (id in ids) {
        if (fileBasedIndex.needsFileContentLoading(id)) {
          val nowTime = System.nanoTime()
          try {
            if (!processor.processUpToDateFile(indexedFile, inputId, id)) {
              if (!wasInvalidated) {
                cleanProcessingFlag(indexedFile.file)
              }
              wasInvalidated = true
            }
          }
          finally {
            fileStatusBuilder.times.timeProcessingUpToDateFiles += System.nanoTime() - nowTime
          }
        }
      }
    }
    return wasInvalidated
  }

  private fun applyOrScheduleRequiredIndex(
    indexId: ID<*, *>,
    fileStatusBuilder: UnindexedFileStatusBuilder,
    indexedFile: IndexedFileImpl,
    inputId: Int,
    indexingStamp: FileIndexingStamp,
  ) {
    if (FileBasedIndexScanUtil.isManuallyManaged(indexId)) return
    if (!RebuildStatus.isOk(indexId)) {
      fileStatusBuilder.mayMarkFileIndexed = false
      return
    }

    try {
      var fileIndexingState = fileBasedIndex.getIndexingState(indexedFile, indexId, indexingStamp)
      if (fileIndexingState.isUpToDate && shouldProcessUpToDateFiles) {
        fileIndexingState = processUpToDateFileByInfrastructureExtensions(indexedFile, inputId, indexId, fileStatusBuilder, indexingStamp)
      }
      if (fileIndexingState.updateRequired()) {
        if (FileBasedIndexEx.doTraceStubUpdates(indexId)) {
          FileBasedIndexImpl.LOG.info(
            "Scheduling indexing of ${getLogString(indexedFile)} by request of index $indexId" +
            (if (fileStatusBuilder.indexInfrastructureExtensionInvalidated) " because extension invalidated;" else ";") +
            "indexing state = $fileIndexingState"
          )
        }

        fileStatusBuilder.addUnindexedState(fileIndexingState, indexId)

        if (!tryIndexWithoutContent(indexedFile, inputId, indexId, fileStatusBuilder)) {
          // NOTE! Do not break the loop here. We must process ALL IDs and pass them to the FileIndexingStatusProcessor
          // so that it can invalidate all "indexing states" (by means of clearing IndexingStamp)
          // for all indexes that became invalid. See IDEA-252846 for more details.
          fileStatusBuilder.shouldIndex = true
        }
      }
    }
    catch (e: RuntimeException) {
      val cause = e.cause
      if (cause is IOException || cause is StorageException) {
        LOG.info(e)
        fileBasedIndex.requestRebuild(indexId, cause)
      }
      else {
        throw e
      }
    }
  }

  private fun processUpToDateFileByInfrastructureExtensions(
    indexedFile: IndexedFileImpl,
    inputId: Int,
    indexId: ID<*, *>,
    fileStatusBuilder: UnindexedFileStatusBuilder,
    indexingStamp: FileIndexingStamp,
  ): FileIndexingStateWithExplanation {
    // quick path: shared indexes do not have data for contentless indexes
    if (!fileBasedIndex.needsFileContentLoading(indexId)) return FileIndexingStateWithExplanation.upToDate()

    val nowTime = System.nanoTime()
    try {
      for (processor in stateProcessors) {
        if (!processor.processUpToDateFile(indexedFile, inputId, indexId)) {
          fileStatusBuilder.indexInfrastructureExtensionInvalidated = true
        }
      }
      return if (fileStatusBuilder.indexInfrastructureExtensionInvalidated) {
        fileBasedIndex.getIndexingState(indexedFile, indexId, indexingStamp)
      }
      else {
        FileIndexingStateWithExplanation.upToDate()
      }
    }
    finally {
      fileStatusBuilder.times.timeProcessingUpToDateFiles += System.nanoTime() - nowTime
    }
  }

  private fun removeIndexedValue(
    indexedFile: IndexedFileImpl,
    inputId: Int,
    indexId: ID<*, *>,
    fileStatusBuilder: UnindexedFileStatusBuilder,
  ) {
    val remover = fileBasedIndex.createSingleIndexRemover(indexId, indexedFile.file, IndexedFileWrapper(indexedFile), inputId,
                                                          fileStatusBuilder.applicationMode) ?: return
    fileStatusBuilder.addRemover(remover)
  }

  private fun tryIndexWithoutContent(
    indexedFile: IndexedFileImpl,
    inputId: Int,
    indexId: ID<*, *>,
    fileStatusBuilder: UnindexedFileStatusBuilder,
  ): Boolean {
    if (fileBasedIndex.needsFileContentLoading(indexId)) {
      val nowTime = System.nanoTime()
      val wasIndexedByInfrastructure = try {
        tryIndexWithoutContentViaInfrastructureExtension(indexedFile, inputId, indexId)
      }
      finally {
        fileStatusBuilder.times.timeIndexingWithoutContentViaInfrastructureExtension += System.nanoTime() - nowTime
      }
      if (wasIndexedByInfrastructure) {
        fileStatusBuilder.indexesWereProvidedByInfrastructureExtension = true
      }
      return wasIndexedByInfrastructure
    }

    val applier = fileBasedIndex.createSingleIndexValueApplier<Any?>(indexId, indexedFile.file, inputId, IndexedFileWrapper(indexedFile))
                  ?: return true
    fileStatusBuilder.addApplier(applier)
    return true
  }

  private fun finishGettingStatus(
    file: VirtualFile,
    indexedFile: IndexedFileImpl,
    inputId: Int,
    fileStatusBuilder: UnindexedFileStatusBuilder,
    indexingStamp: FileIndexingStamp,
  ) {
    if (shouldForceReindexing(indexedFile, indexingStamp)) {
      fileBasedIndex.dropNontrivialIndexedStates(inputId)
      fileStatusBuilder.shouldIndex = true
    }

    IndexingStamp.flushCache(inputId)
    if (!fileStatusBuilder.shouldIndex && fileStatusBuilder.mayMarkFileIndexed) {
      setFileIndexed(file, indexingStamp)
    }
  }

  /** Returns whether the trigger requires reindexing, avoiding an [IndexedFile] allocation when no trigger is configured. */
  private fun shouldForceReindexing(vFile: VirtualFile, indexingStamp: FileIndexingStamp): Boolean =
    if (forceReindexingTrigger == null) false
    else shouldForceReindexing(IndexedFileImpl(vFile, project), indexingStamp)

  /** Returns whether the trigger requires reindexing regardless of the file's current indexing status. */
  private fun shouldForceReindexing(indexedFile: IndexedFile, indexingStamp: FileIndexingStamp): Boolean =
    forceReindexingTrigger != null && forceReindexingTrigger.test(indexedFile, indexingStamp)

  private fun tryIndexWithoutContentViaInfrastructureExtension(fileContent: IndexedFile, inputId: Int, indexId: ID<*, *>): Boolean {
    for (processor in stateProcessors) {
      if (processor.tryIndexFileWithoutContent(fileContent, inputId, indexId)) {
        fileBasedIndex.getIndex(indexId).setIndexedStateForFile(inputId, fileContent, true)
        if (FileBasedIndexEx.doTraceStubUpdates(indexId)) {
          LOG.info("File ${getLogString(fileContent)} indexed using extension for $indexId without content")
        }
        return true
      }
    }
    return false
  }

  companion object {
    private val LOG = Logger.getInstance(UnindexedFilesFinder::class.java)

    private fun getLogString(indexedFile: IndexedFile): String {
      val file = indexedFile.file
      return if (file is VirtualFileWithId) "${indexedFile.fileName} (id=${file.id})" else indexedFile.fileName
    }
  }
}
