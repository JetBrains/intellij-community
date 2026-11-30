// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileTypes.FileTypeEvent
import com.intellij.openapi.fileTypes.FileTypeListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.DumbModeTask
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.DumbServiceImpl
import com.intellij.openapi.project.UnindexedFilesScannerExecutor
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.psi.stubs.StubIndexExtension
import com.intellij.util.concurrency.Semaphore
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.indexing.IndexingFlag.cleanupProcessedFlag
import com.intellij.util.indexing.InitialScanningSkipReporter.SourceOfScanning
import com.intellij.util.indexing.PersistentDirtyFilesQueue.getQueueFile
import com.intellij.util.indexing.PersistentDirtyFilesQueue.readProjectDirtyFilesQueue
import com.intellij.util.indexing.diagnostic.ScanningType.FULL_ON_INDEX_RESTART
import com.intellij.util.indexing.diagnostic.ScanningType.PARTIAL_ON_INDEX_RESTART
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import java.util.SortedSet

@ApiStatus.Internal
class FileBasedIndexTumbler(private val reason: @NonNls String) {
  // A getter, not a field: a lazy plugin listener constructs the tumbler while the message bus computes its subscribers,
  // and the first creation of the index subscribes to the same bus.
  private val fileBasedIndex: FileBasedIndexImpl
    get() = FileBasedIndex.getInstance() as FileBasedIndexImpl
  private val dumbModeSemaphore = Semaphore()

  private var nestedLevelCount = 0
  private var lightweightMode = false
  private var snapshot: FbiSnapshot? = null
  private var fileTypeTracker: FileTypeTracker? = null
  private var allowSkippingFullScanning: Boolean = false

  @ApiStatus.Internal
  @TestOnly
  fun allowSkippingFullScanning() {
    allowSkippingFullScanning = true
  }

  /** Closes storage without checking for plugin changes. Pair with [turnOnLightweight] in `finally` */
  @ApiStatus.Internal
  fun turnOffLightweight() {
    turnOff(lightweight = true)
  }

  /** Restores pending work and permits partial scanning when the index state allows it */
  @ApiStatus.Internal
  fun turnOnLightweight() {
    turnOn(beforeIndexTasksStarted = null, lightweight = true)
  }

  fun turnOff() {
    turnOff(lightweight = false)
  }

  private fun turnOff(lightweight: Boolean) {
    LOG.info("Turning off file-based index. Reason: `$reason`. Nested level count: before=$nestedLevelCount, after=${nestedLevelCount + 1}")
    val app = ApplicationManager.getApplication()
    ThreadingAssertions.assertEventDispatchThread()
    LOG.assertTrue(!app.isWriteAccessAllowed)
    check(nestedLevelCount == 0 || lightweightMode == lightweight) { "Cannot mix index restart modes" }
    try {
      if (nestedLevelCount == 0) {
          lightweightMode = lightweight
          var interruptedWork = false
          val wasUp = dumbModeSemaphore.isUp
          dumbModeSemaphore.down()
          if (wasUp) {
            for (project in ProjectUtil.getOpenProjects()) {
              val scannerExecutor = UnindexedFilesScannerExecutor.getInstance(project)
              scannerExecutor.suspendQueue()
              if (lightweight) {
                interruptedWork = interruptedWork || scannerExecutor.isRunning.value || scannerExecutor.hasQueuedTasks ||
                                  DumbService.isDumb(project)
              }
              scannerExecutor.cancelAllTasksAndWait()

              val perProjectIndexingQueue = project.getService(PerProjectIndexingQueue::class.java)
              if (lightweight) {
                val queuedFiles = perProjectIndexingQueue.getAndResetQueuedFiles()
                interruptedWork = interruptedWork || !queuedFiles.isEmpty
              }
              else {
                perProjectIndexingQueue.clear()
              }

              val dumbService = DumbService.getInstance(project)
              dumbService.cancelAllTasksAndWait()
              val task = WaitForSemaphoreInDumbModeTask(dumbModeSemaphore, reason)
              // Register before the queue: the synchronous test mode runs and disposes the task inside `queue`.
              Disposer.register(project, task)
              task.queue(project)
            }
          }

        LOG.assertTrue(fileTypeTracker == null)
        if (!lightweight) {
          fileTypeTracker = FileTypeTracker()
        }
        fileBasedIndex.waitUntilIndicesAreInitialized()
        if (lightweight) {
          // Shutdown clears the in-memory queues; partial scanning needs their contents after reopening
          fileBasedIndex.persistOpenProjectsDirtyFiles()
        }
        fileBasedIndex.performShutdown(/*keepConnection: */ true, reason)
        fileBasedIndex.dropRegisteredIndexes()
        val indexesAreOk = RebuildStatus.isOk()
        RebuildStatus.reset()
        IndexingStamp.dropTimestampMemoryCaches()
        LOG.assertTrue(snapshot == null)
        snapshot = when {
          !indexesAreOk || interruptedWork -> FbiSnapshot.RebuildRequired
          lightweight -> null
          else -> FbiSnapshot.Impl.capture()
        }
      }
    }
    finally {
      nestedLevelCount++
    }
  }

  @JvmOverloads
  fun turnOn(beforeIndexTasksStarted: Runnable? = null) {
    turnOn(beforeIndexTasksStarted, lightweight = false)
  }

  private fun turnOn(beforeIndexTasksStarted: Runnable?, lightweight: Boolean) {
    LOG.info("Turning on file-based index. Reason: `$reason`. Nested level count: before=$nestedLevelCount, after=${nestedLevelCount - 1}")
    LOG.assertTrue(ApplicationManager.getApplication().isWriteIntentLockAcquired)
    check(lightweightMode == lightweight) { "Cannot mix lightweight/!lightweight index restart modes" }
    nestedLevelCount--
    LOG.assertTrue(nestedLevelCount >= 0, "nestedLevelCount is less than 0: $nestedLevelCount. " +
                                          "This probably means that DynamicPluginListener.plugin[Un]Loaded event was fired without corresponding 'before' event")
    if (nestedLevelCount == 0) {
      try {
        // loadIndexes() or other initialization parts can consume the marker
        val invalidationRequestedBeforeReload = CorruptionMarker.requireInvalidation()
        fileBasedIndex.loadIndexes()
        if (DumbServiceImpl.isSynchronousTaskExecution) {
          fileBasedIndex.waitUntilIndicesAreInitialized()
        }
        for (project in ProjectUtil.getOpenProjects()) {
          UnindexedFilesScannerExecutor.getInstance(project).resumeQueue()
          FileBasedIndexInfrastructureExtension.attachAllExtensionsData(project)
        }
        dumbModeSemaphore.up()

        val runRescanning = lightweight || invalidationRequestedBeforeReload || CorruptionMarker.requireInvalidation() ||
                            (Registry.`is`("run.index.rescanning.on.plugin.load.unload") ||
                            snapshot is FbiSnapshot.RebuildRequired ||
                            FbiSnapshot.Impl.isRescanningRequired(snapshot as FbiSnapshot.Impl, FbiSnapshot.Impl.capture()))
        if (runRescanning) {
          val registeredIndexes = fileBasedIndex.registeredIndexes
          val skipFullScanning = if (lightweight) {
            snapshot !is FbiSnapshot.RebuildRequired && !registeredIndexes.wasCorrupted
          }
          else {
            allowSkippingFullScanning
          }
          beforeIndexTasksStarted?.run()
          if (!skipFullScanning) {
            cleanupProcessedFlag(reason)
          }
          for (project in ProjectUtil.getOpenProjects()) {
            val projectQueueFile = project.getQueueFile()
            val projectDirtyFilesQueue = readProjectDirtyFilesQueue(projectQueueFile, ManagingFS.getInstance().creationTimestamp)
            fileBasedIndex.dirtyFiles.getProjectDirtyFiles(project)?.addFiles(projectDirtyFilesQueue.fileIds)
            fileBasedIndex.setLastSeenIndexInOrphanQueue(project, projectDirtyFilesQueue.lastSeenIndexInOrphanQueue)
            val indexesWereCorrupted = registeredIndexes.wasCorrupted
            val indexesCleanupJob = scanAndIndexProjectAfterOpen(
              project = project,
              orphanQueue = registeredIndexes.orphanDirtyFilesQueue,
              orphanQueueDiscardReason = registeredIndexes.orphanDirtyFilesQueueDiscardReason,
              additionalOrphanDirtyFiles = emptySet(),
              projectDirtyFilesQueue = projectDirtyFilesQueue,

              allowSkippingFullScanning = skipFullScanning && !indexesWereCorrupted,
              requireReadingIndexableFilesIndexFromDisk = !skipFullScanning,
              coroutineScope = (project as ComponentManagerEx).getCoroutineScope(),
              indexingReason = "On FileBasedIndexTumbler.turnOn (reason=$reason)",
              fullScanningType = FULL_ON_INDEX_RESTART,
              partialScanningType = PARTIAL_ON_INDEX_RESTART,
              registeredIndexesWereCorrupted = indexesWereCorrupted,
              sourceOfScanning = SourceOfScanning.IndexTumblerOn,
            )
            indexesCleanupJob?.forgetProjectDirtyFilesOnCompletion(fileBasedIndex, project, projectDirtyFilesQueue, registeredIndexes.orphanDirtyFilesQueue.untrimmedSize)
          }
          LOG.info("Index rescanning has been started. Reason: `$reason`")
        }
        else {
          LOG.info("Index rescanning has been skipped. Reason `$reason`")
        }
      }
      finally {
        fileTypeTracker?.let { Disposer.dispose(it) }
        fileTypeTracker = null
        snapshot = null
      }
    }
  }

  @ApiStatus.Internal
  companion object {
    private val LOG = logger<FileBasedIndexTumbler>()

    /**
     * Keeps the project dumb while the index is off.
     * The task ends when [turnOn] releases the semaphore, when the dumb queue cancels it, or when the project disposes it.
     * The project disposes it when the module of the tumbler unloads, because the unload disposes the children of the project
     * whose class comes from the unloaded module. The `turnOn` of that unload never runs: the unload drops the listener first.
     */
    private class WaitForSemaphoreInDumbModeTask(val semaphore: Semaphore,
                                                 val reason: String) : DumbModeTask() {
      override fun performInDumbMode(indicator: ProgressIndicator) {
        if (DumbServiceImpl.isSynchronousTaskExecution) {
          return // TODO: this will be a deadlock otherwise (IJPL-578)
        }
        indicator.text = IndexingBundle.message("indexes.reloading")
        ProgressIndicatorUtils.awaitWithCheckCanceled(semaphore, indicator)
      }

      override fun toString(): String {
        return "$reason (re-load indexes)"
      }

      override fun tryMergeWith(taskFromQueue: DumbModeTask): DumbModeTask? =
        if (taskFromQueue is WaitForSemaphoreInDumbModeTask && taskFromQueue.semaphore === semaphore) this else null
    }
  }
}

internal sealed class FbiSnapshot {
  internal object RebuildRequired : FbiSnapshot()

  internal data class Impl(private val ideIndexVersion: MyIdeIndexVersion) : FbiSnapshot() {
    companion object {
      fun capture(): Impl {
        val additionalLibraryRootsProvider: SortedSet<String> = AdditionalLibraryRootsProvider.EP_NAME.extensionList.map { it.toString() }.toSortedSet()
        val indexableSetContributor: SortedSet<String> = IndexableSetContributor.EP_NAME.extensionList.map { it.debugName }.toSortedSet()

        val baseIndexes: Map<String, String> = emptyMap()
        val fileBasedIndexVersions =
          IndexInfrastructureVersionBase.fileBasedIndexVersions(FileBasedIndexExtension.EXTENSION_POINT_NAME.extensionList) { it.version.toString() }
        val stubIndexVersions = IndexInfrastructureVersionBase.stubIndexVersions(StubIndexExtension.EP_NAME.extensionList)
        val stubFileElementTypeVersions = IndexInfrastructureVersionBase.stubFileElementTypeVersions()
        val compositeBinaryStubFileBuilderVersions = IndexInfrastructureVersionBase.getAllCompositeBinaryFileStubBuilderVersions()

        return Impl(MyIdeIndexVersion(additionalLibraryRootsProvider,
                                      indexableSetContributor,
                                      baseIndexes,
                                      fileBasedIndexVersions,
                                      stubIndexVersions,
                                      stubFileElementTypeVersions,
                                      compositeBinaryStubFileBuilderVersions))
      }

      fun isRescanningRequired(oldFbiSnapshot: Impl, newFbiSnapshot: Impl): Boolean {
        val oldVersion = oldFbiSnapshot.ideIndexVersion
        val newVersion = newFbiSnapshot.ideIndexVersion

        if (oldVersion.myBaseIndexes != newVersion.myBaseIndexes) {
          return true
        }

        if (oldVersion.myStubFileElementTypeVersions != newVersion.myStubFileElementTypeVersions) {
          return true
        }

        if (oldVersion.myCompositeBinaryStubFileBuilderVersions != newVersion.myCompositeBinaryStubFileBuilderVersions) {
          return true
        }

        if (oldVersion.myStubIndexVersions != newVersion.myStubIndexVersions) {
          return true
        }

        if (oldVersion.myFileBasedIndexVersions.entries.containsAll(newVersion.myFileBasedIndexVersions.entries) &&
            oldVersion.additionalLibraryRootsProvider.containsAll(newVersion.additionalLibraryRootsProvider) &&
            oldVersion.indexableSetContributor.containsAll(newVersion.indexableSetContributor)) {
          return false
        }

        return true
      }
    }
  }
}

internal class MyIdeIndexVersion(val additionalLibraryRootsProvider: SortedSet<String>,
                                 val indexableSetContributor: SortedSet<String>,
                                 baseIndexes: Map<String, String>,
                                 fileBasedIndexVersions: Map<String, FileBasedIndexVersionInfo>,
                                 stubIndexVersions: Map<String, String>,
                                 stubFileElementTypeVersions: Map<String, String>,
                                 compositeBinaryStubFileBuilderVersions: Map<String, String>) : IndexInfrastructureVersionBase(
  baseIndexes,
  fileBasedIndexVersions,
  stubIndexVersions,
  stubFileElementTypeVersions,
  compositeBinaryStubFileBuilderVersions) {

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    if (!super.equals(other)) return false

    other as MyIdeIndexVersion

    if (additionalLibraryRootsProvider != other.additionalLibraryRootsProvider) return false
    if (indexableSetContributor != other.indexableSetContributor) return false

    return true
  }

  override fun hashCode(): Int {
    var result = super.hashCode()
    result = 31 * result + additionalLibraryRootsProvider.hashCode()
    result = 31 * result + indexableSetContributor.hashCode()
    return result
  }
}

private class FileTypeTracker: Disposable {
  var changed: Boolean = false

  init {
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(FileTypeManager.TOPIC, object : FileTypeListener {
      override fun beforeFileTypesChanged(event: FileTypeEvent) {
        changed = true
      }
    })
  }

  override fun dispose() = Unit
}