// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs

import com.intellij.codeInsight.daemon.impl.FileStatusMap
import com.intellij.diagnostic.PerformanceWatcher
import com.intellij.diagnostic.PerformanceWatcher.Companion.takeSnapshot
import com.intellij.ide.IdeCoreBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ModalityState.any
import com.intellij.openapi.application.ModalityState.nonModal
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.util.ProgressIndicatorWithDelayedPresentation
import com.intellij.openapi.progress.withWriteActionTitle
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.impl.VirtualFileManagerImpl
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import com.intellij.openapi.vfs.impl.local.withPrefetchForRemoteRoots
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.impl.VfsThreadingUtil
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSImpl
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.Semaphore
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.util.progress.waitForMaybeCancellable
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Predicate
import kotlin.concurrent.Volatile
import kotlin.math.min

private val LOG = Logger.getInstance(RefreshSession::class.java)
private val RETRY_LIMIT = SystemProperties.getIntProperty("refresh.session.retry.limit", 3)
private val DURATION_REPORT_THRESHOLD_MS = SystemProperties.getIntProperty("refresh.session.duration.report.threshold.seconds", -1) * 1000L
private const val PROGRESS_THRESHOLD_MILLIS = 5000

internal enum class RefreshScanPriority { NORMAL, HIGH, EDT }

internal data class ScanSessionStats(val timeInQueue: Long, val priority: RefreshScanPriority)

@ConsistentCopyVisibility
internal data class NewChildren internal constructor(
  val requestor: Any?,
  val file: VirtualFile?,
  val children: MutableList<String>,
)

@Suppress("SplitModeApiUsage")
internal class RefreshSessionImpl internal constructor(
  val isAsynchronous: Boolean,
  private val isRecursive: Boolean,
  private val isBackground: Boolean,
  internal val finishRunnable: Runnable?,
  modality: ModalityState,
) : RefreshSession() {
  internal val modality: ModalityState = if (modality !== any()) modality else nonModal()

  private val startTrace: Throwable?
  private val semaphore = Semaphore()

  private var workQueue: MutableList<VirtualFile> = ArrayList()
  private var newFilesCaseSensitive: MutableMap<NewVirtualFile, NewChildren> = LinkedHashMap()


  private val _events: MutableList<VFileEvent> = ArrayList()
  @Suppress("ConvertToExplicitBackingFields")
  internal val events: List<VFileEvent>
    get() = _events

  @Volatile private var worker: RefreshWorker? = null
  @Volatile private var canceled = false
  @Volatile private var launched = false
  @Volatile private var eventCount = 0

  /**
   * Files are kept in this batch from the moment this session's scan detected on-disk changes, and until the change events
   * are applied to VFS; I.e. these are files in 'actualizing' state.
   */
  @Volatile private var actualizingFiles: InFlightScans.Batch? = null

  init {
    TransactionGuard.getInstance().assertWriteSafeContext(this.modality)
    val app = ApplicationManager.getApplication()
    startTrace = if (app.isUnitTestMode() && (isAsynchronous || !app.isDispatchThread())) Throwable() else null
    if (LOG.isDebugEnabled()) {
      LOG.debug("RefreshSessionImpl created. Trace.", Throwable())
    }
  }

  internal constructor(files: List<VirtualFile>) : this(false, true, true, null, ModalityState.defaultModalityState()) {
    addAllFiles(files)
  }

  internal constructor(async: Boolean, events: List<VFileEvent>) : this(async, false, false, null, ModalityState.defaultModalityState()) {
    addEvents(events)
  }

  override fun addFile(file: VirtualFile) {
    checkState()
    doAddFile(file)
  }

   override fun addAllFiles(files: Collection<VirtualFile>) {
    checkState()
    for (file in files) doAddFile(file)
  }

  override fun addNewChildren(parent: VirtualFile, childrenNames: Collection<String>, requestor: Any?) {
    addNewChildren(parent, childrenNames, null, requestor)
  }

  override fun addCopyFile(newParent: VirtualFile, newName: String, file: VirtualFile, requestor: Any?) {
    addNewChildren(newParent, listOf(newName), file, requestor)
  }

  /**
   * Scan those children if they are not cached in VFS and recursively preload their children.
   *
   * When [file] is `null`, newly found children are reported as create events. Otherwise, [file] is
   * reported as being copied to [parent] with the name from [childrenNames]. A non-null [file]
   * requires exactly one child name.
   *
   * The [requestor] is used as the requestor of the resulting VFS events. All calls for the same
   * [parent] in one session must use the same requestor and source file. A session cannot mix create
   * and copy requests.
   */
  private fun addNewChildren(parent: VirtualFile, childrenNames: Collection<String>, file: VirtualFile?, requestor: Any?) {
    checkState()
    require(file == null || childrenNames.size == 1) { "A copy request must have exactly one child name" }
    if (childrenNames.isEmpty()) return
    if (parent !is NewVirtualFile) {
      LOG.debug("skipped parent: $parent / ${parent.javaClass}")
      return
    }
    val newChildren = newFilesCaseSensitive[parent]
    if (newChildren != null) {
      if (newChildren.requestor !== requestor) {
        throw IllegalArgumentException("Different requestors are not allowed for the same parent: $parent")
      }
      if (newChildren.file != null) {
        throw IllegalArgumentException("Can't copy the same file twice. file: ${newChildren.file}")
      }
      newChildren.children.addAll(childrenNames)
      return
    }

    val creatingCopies = file != null
    if (newFilesCaseSensitive.values.any { (it.file != null) != creatingCopies }) {
      throw IllegalArgumentException("A refresh session cannot create children and copies at the same time")
    }
    newFilesCaseSensitive[parent] = NewChildren(requestor, file, childrenNames.toMutableList())
  }

  private fun checkState() {
    check(!canceled) { "Already canceled" }
    check(!launched) { "Already launched" }
  }

  private fun doAddFile(file: VirtualFile) {
    if (file is NewVirtualFile) {
      workQueue.add(file)
    }
    else {
      LOG.debug("skipped: ${file} / ${file.javaClass}")
    }
  }

  override fun launch() {
    if (prepareExecution()) return
    (RefreshQueue.getInstance() as RefreshQueueImpl).execute(this)
  }

  override suspend fun executeInBackgroundWriteAction(highPriority: Boolean) {
    if (prepareExecution()) return
    (RefreshQueue.getInstance() as RefreshQueueImpl).executeSuspending(this, highPriority)
  }

  fun prepareExecution(): /* if nothing to do */ Boolean {
    checkState()
    if (workQueue.isEmpty() && newFilesCaseSensitive.isEmpty() && _events.isEmpty()) {
      if (finishRunnable == null) return true
      LOG.warn(Exception("no files to refresh"))
    }
    launched = true
    semaphore.down()
    return false
  }

  val isEventSession: Boolean
    get() = workQueue.isEmpty() && newFilesCaseSensitive.isEmpty() && !_events.isEmpty()

  fun scan(stats: ScanSessionStats): Collection<VFileEvent> {
    val workQueue = workQueue
    this.workQueue = mutableListOf()
    val newFilesCaseSensitive = newFilesCaseSensitive
    this.newFilesCaseSensitive = LinkedHashMap()
    if (workQueue.isEmpty() && newFilesCaseSensitive.isEmpty()) return _events

    // scan cleans 'file.dirty' mark, but adds the cleaned files to the 'actualizing' (=in-flight) batch until the
    // events are applied (see [terminate]):
    val inFlightScans = (RefreshQueue.getInstance() as RefreshQueueImpl).inFlightScans
    val scanBatch = inFlightScans.begin()
    actualizingFiles = scanBatch

    val fileNeedsScan = Predicate<NewVirtualFile> { file ->
      //Order is important: read .dirty flag before the accessing the inFlightScans, because a scan
      // adds the file to the inFlightScans before it cleans the .dirty flag on the file
      if (file.isDirty()) return@Predicate true

      if (isAsynchronous) return@Predicate false

      // A synchronous refresh promises an up-to-date VFS on return, so it does not trust the files that another session has
      // scanned and has not applied yet: it re-scans them
      return@Predicate inFlightScans.isActualizingElsewhere(file.id, scanBatch)
    }
    val forceRefresh = !isRecursive && !this.isAsynchronous // shallow sync refresh (e.g., project config files on open)

    val fs = LocalFileSystem.getInstance()
    if (!forceRefresh && fs is LocalFileSystemImpl) {
      fs.markSuspiciousFilesDirty(workQueue)
    }

    if (LOG.isTraceEnabled) LOG.trace("scanning ${workQueue}")

    var t = System.nanoTime()
    var snapshot: PerformanceWatcher.Snapshot? = null
    var types: MutableMap<String?, Int?>? = null
    if (DURATION_REPORT_THRESHOLD_MS > 0) {
      snapshot = takeSnapshot()
      types = HashMap()
    }

    val refreshRoots = ArrayList<NewVirtualFile>(workQueue.size)
    for (file in workQueue) {
      if (canceled) break

      val nvf = file as NewVirtualFile
      if (forceRefresh) {
        nvf.markDirty()
      }
      if (!fileNeedsScan.test(nvf)) {
        continue
      }
      refreshRoots.add(nvf)

      if (types != null) {
        val type = if (!file.isDirectory()) "file" else if (file.getFileSystem() is ArchiveFileSystem) "arc" else "dir"
        types[type] = types.getOrDefault(type, 0)!! + 1
      }
    }

    var count = 0
    val events = ArrayList<VFileEvent?>()
    // a shallow scan lists only the roots, one request each; a tree prefetch would walk the whole remote tree under them
    val prefetchRoots = if (isRecursive) refreshRoots else emptyList()
    withPrefetchForRemoteRoots(prefetchRoots) {
      do {
        if (canceled) break
        if (LOG.isTraceEnabled) LOG.trace("try=${count}")

        val worker = RefreshWorker(refreshRoots, isRecursive, scanBatch, fileNeedsScan)
        this.worker = worker
        events.addAll(worker.scanNewFiles(newFilesCaseSensitive))
        if (refreshRoots.isNotEmpty()) {
          events.addAll(worker.scan())
        }
        this.worker = null

        count++
        if (LOG.isTraceEnabled) LOG.trace("events=${events.size}")
      }
      while (isRecursive && !isBackground && count < RETRY_LIMIT && workQueue.any { f -> (f as NewVirtualFile).isDirty() })
    }

    t = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t)
    var localRoots = 0
    var archiveRoots = 0
    var otherRoots = 0
    for (file in refreshRoots) {
      if (file.getFileSystem() is LocalFileSystem) localRoots++
      else if (file.getFileSystem() is ArchiveFileSystem) archiveRoots++
      else otherRoots++
    }
    VfsUsageCollector.logRefreshSession(isRecursive,
                                        localRoots,
                                        archiveRoots,
                                        otherRoots,
                                        canceled,
                                        stats.timeInQueue,
                                        t,
                                        count,
                                        stats.priority)
    if (LOG.isTraceEnabled) {
      LOG.trace("${if (canceled) "cancelled" else "done"}, ${t} ms, tries ${count}, events ${events}")
    }
    else if (snapshot != null && (t > DURATION_REPORT_THRESHOLD_MS || LOG.isDebugEnabled)) {
      snapshot.logResponsivenessSinceCreation(String.format(
        "Refresh session (queue size: %s, scanned: %s, result: %s, tries: %s, events: %d)",
        workQueue.size, types, if (canceled) "cancelled" else "done", count, events.size
      ))
    }

    val result = if (events.isEmpty()) mutableListOf() else LinkedHashSet(events.filterNotNull())
    eventCount = result.size
    return result
  }

  override fun addEvents(events: List<VFileEvent>) {
    _events.addAll(events)
  }

  override fun cancel() {
    canceled = true

    worker?.cancel()
  }

  @RequiresEdt
  @RequiresWriteLock(generateAssertion = false /* IJPL-115548 */)
  fun fireEvents(events: List<CompoundVFileEvent>, appliers: AsyncEventSupport.ChangeAppliers, excludeAsyncListeners: Boolean) {
    try {
      val app = ApplicationManagerEx.getApplicationEx()
      if ((finishRunnable != null || !events.isEmpty()) && !app.isDisposed()) {
        if (LOG.isDebugEnabled()) LOG.debug("[EDT] ${events.size} events are about to fire: ${events}")
        app.runWriteActionWithNonCancellableProgressInDispatchThread(IdeCoreBundle.message("progress.title.file.system.synchronization"), null, null, Consumer { indicator ->
          indicator!!.setText(IdeCoreBundle.message("progress.text.processing.detected.file.changes", events.size))
          if (indicator is ProgressIndicatorWithDelayedPresentation) {
            indicator.setDelayInMillis(PROGRESS_THRESHOLD_MILLIS)
          }
         doFireEvents(events, appliers, excludeAsyncListeners)
        })
      }
    }
    finally {
      terminate()
    }
  }

  /**
   * Can work in both EDT and BGT
   */
  @RequiresWriteLock
  private fun fireEventsInWriteAction(events: List<CompoundVFileEvent>, appliers: AsyncEventSupport.ChangeAppliers, excludeAsyncListeners: Boolean) {
    val manager = VirtualFileManager.getInstance() as VirtualFileManagerImpl

    // the change appliers run outside PersistentFSImpl.processEventsImpl and need the same protection, see PersistentFSImpl.nonCancellableEventProcessing
    PersistentFSImpl.nonCancellableEventProcessing().use {
      invokeOnEdt {
        manager.fireBeforeRefreshStart(this.isAsynchronous)
      }
      try {
        AsyncEventSupport.processEventsFromRefresh(events, appliers, excludeAsyncListeners)
      }
      catch (e: AssertionError) {
        if (FileStatusMap.CHANGES_NOT_ALLOWED_DURING_HIGHLIGHTING == e.message) {
          throw AssertionError("VFS changes are not allowed during highlighting", startTrace)
        }
        throw e
      }
      finally {
        invokeOnEdt {
          try {
            manager.fireAfterRefreshFinish(this.isAsynchronous)
          }
          finally {
            finishRunnable?.run()
          }
        }
      }
    }
  }

  private fun invokeOnEdt(r: Runnable) {
    VfsThreadingUtil.runActionOnEdtRegardlessOfCurrentThread(r)
  }


  @RequiresWriteLock
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun fireEventsInBackgroundWriteAction(events: List<CompoundVFileEvent>, appliers: AsyncEventSupport.ChangeAppliers, excludeAsyncListeners: Boolean) {
    try {
      val app = ApplicationManagerEx.getApplicationEx()
      if ((finishRunnable != null || !events.isEmpty()) && !app.isDisposed()) {
        if (LOG.isDebugEnabled()) LOG.debug("[BG] ${events.size} events are about to fire: ${events}")
        withWriteActionTitle(IdeCoreBundle.message("progress.title.file.system.synchronization")) {
          doFireEvents(events, appliers, excludeAsyncListeners)
        }
      }
    }
    finally {
      terminate()
    }
  }

  fun terminate() {
    releaseScannedFiles()
    semaphore.up()
  }

  /** The events are applied, or the scan has failed: the scanned files are no longer in flight */
  fun releaseScannedFiles() {
    actualizingFiles?.release()
  }

  @RequiresWriteLock
  private fun doFireEvents(events: List<CompoundVFileEvent>, appliers: AsyncEventSupport.ChangeAppliers, excludeAsyncListeners: Boolean) {
    var t = System.nanoTime()
    fireEventsInWriteAction(events, appliers, excludeAsyncListeners)
    t = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t)
    if (t > PROGRESS_THRESHOLD_MILLIS) {
      val eventsToLog = StringUtil.trimLog(events.subList(0, min(events.size, 100)).toString(), 10000)
      LOG.warn("Long VFS change processing (${t}ms, ${events.size} events): ${eventsToLog}")
    }
  }

  fun waitFor() {
    semaphore.waitForMaybeCancellable()
  }

  fun metric(key: String): Any = when (key) {
    "events" -> eventCount
    else -> throw IllegalArgumentException()
  }

  override fun toString(): String =
    "RefreshSessionImpl: canceled=${canceled} launched=${launched} queue=${workQueue.size} events=${eventCount}"
}
