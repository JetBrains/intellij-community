// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("JAVA_MODULE_DOES_NOT_EXPORT_PACKAGE", "UseOptimizedEelFunctions")
package com.intellij.diagnostic

import com.intellij.diagnostic.PerformanceWatcherImpl.PerformanceWatcherSamplingTask
import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.internal.DebugAttachDetector
import com.intellij.internal.statistic.utils.PluginInfo
import com.intellij.internal.statistic.utils.getPluginInfoByDescriptor
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.impl.ApplicationInfoImpl
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.application.impl.ModalityStateEx
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.progress.util.SuvorovProgress
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.util.registry.RegistryValue
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.IntelliJCoroutinesFacade
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.AppScheduledExecutorService
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.containers.UList
import com.intellij.util.io.basicAttributesIfExists
import com.intellij.util.io.blockingDispatcher
import com.intellij.util.io.sanitizeFileName
import com.intellij.util.ui.RawSwingDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import sun.awt.ModalityEvent
import sun.awt.ModalityListener
import sun.awt.SunToolkit
import java.awt.Toolkit
import java.io.IOException
import java.lang.management.ThreadInfo
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.useDirectoryEntries
import kotlin.math.min
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit
import kotlin.time.toDuration

private val LOG: Logger
  get() = logger<PerformanceWatcherImpl>()

private const val TOLERABLE_LATENCY = 100L
private const val THREAD_DUMPS_PREFIX = "threadDumps-"
private const val DURATION_FILE_NAME = ".duration"
private const val PID_FILE_NAME = ".pid"
private const val MAXIMUM_REQUESTED_CHECKS = 3600
private val DUMP_PROCESSING_TIMEOUT = 2.minutes
private val ideStartTime = ZonedDateTime.now()

private val EP_NAME = ExtensionPointName<FreezeListener>("com.intellij.diagnostic.freezeListener")

private val coroutineDumpGate = CoroutineDumpGate()
private const val SKIPPED_COROUTINE_DUMP_NOTE = "\nCoroutine dump skipped: another freeze thread dump is building one\n"

internal class PerformanceWatcherImpl(providedScope: CoroutineScope) : PerformanceWatcher() {
  private val logDir = PathManager.getLogDir()

  @OptIn(DelicateCoroutinesApi::class)
  private val coroutineScope = providedScope.childScope("PerformanceWatcher", blockingDispatcher)

  @Volatile
  private var swingApdex = ApdexData.EMPTY

  @Volatile
  private var generalApdex = ApdexData.EMPTY

  @Volatile
  private var lastSampling = System.nanoTime()
  private var currentEdtEventChecker: FreezeCheckerTask? = null
  private val freezeIds = AtomicLong()
  private val jitWatcher = JitWatcher()
  private val edtUnresponsiveIntervalLazy: RegistryValue by lazy {
    RegistryManager.getInstance().get("performance.watcher.unresponsive.interval.ms")
  }
  private val forceEdtUnresponsiveIntervalLazy: RegistryValue by lazy {
    RegistryManager.getInstance().get("performance.watcher.unresponsive.interval.force.value")
  }
  private val pooledUnresponsiveIntervalLazy: RegistryValue by lazy {
    RegistryManager.getInstance().get("performance.watcher.pooled.unresponsive.interval.ms")
  }
  private val pooledCompensationIntervalLazy: RegistryValue by lazy {
    RegistryManager.getInstance().get("performance.watcher.pooled.compensation.interval.ms")
  }
  private val maxDumpDurationLazy: RegistryValue by lazy {
    RegistryManager.getInstance().get("performance.watcher.maxDumpDuration.ms")
  }

  private val isActive: Boolean = !ApplicationManager.getApplication().isHeadlessEnvironment
  private var smokeAndMirrorsModalities: MutableList<ModalityStateEx> = mutableListOf()

  private val taskFlow = MutableSharedFlow<FreezeCheckerTask?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  init {
    if (isActive) {
      LOG.debug("Freeze detection started")
      coroutineScope.launch(CoroutineName("EDT Freeze Detector")) {
        asyncInit()

        // ensure Registry is ready before reporting the freezes
        ApplicationManager.getApplication().serviceAsync<RegistryManager>()

        taskFlow.collectLatest { task ->
          if (task == null) return@collectLatest

          delay(unresponsiveInterval.toLong().milliseconds)
          try {
            task.edtFrozen()
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Task edtFrozen failed", e)
          }
        }
      }
    }

    (Toolkit.getDefaultToolkit() as? SunToolkit)?.addModalityListener(object : ModalityListener {
      override fun modalityPushed(ev: ModalityEvent) {}

      override fun modalityPopped(ev: ModalityEvent) {
        if (SuvorovProgress.isOnStack()) return
        stopCurrentTaskAndReEmit(FreezeCheckerTask(System.nanoTime()))
      }
    })
  }

  override fun startSampling() {
    if (!isActive) {
      return
    }

    startEdtSampling()
    startProcessStallWatcher()

    if (Registry.`is`("performance.watcher.pooled.enabled", true)) {
      CoroutineDispatcherWatcher(Dispatchers.Default, coroutineScope, ::calculatePooledUnresponsiveInterval, pooledCompensationInterval)
        .watchDispatcher()
      CoroutineDispatcherWatcher(Dispatchers.IO, coroutineScope, ::calculatePooledUnresponsiveInterval, pooledCompensationInterval)
        .watchDispatcher()
    }
  }

  private fun startEdtSampling() {
    LOG.debug("EDT sampling started")
    coroutineScope.launch(CoroutineName("EDT sampling")) {
      try {
        val samplingIntervalMs = edtSamplingInterval
        @Suppress("KotlinConstantConditions")
        if (samplingIntervalMs <= 0) {
          return@launch
        }

        while (true) {
          delay(samplingIntervalMs.milliseconds)
          samplePerformance(samplingIntervalMs)
        }
      }
      finally {
        LOG.debug("EDT sampling stopped")
      }
    }
  }

  @Volatile
  private var processStallWatcher: ProcessStallWatcher? = null

  /** The process stalls reported between [from] and [to]; none when the process stall watcher does not run. */
  internal fun processStallsBetween(from: ComparableTimeMark, to: ComparableTimeMark): List<ProcessStall> {
    return processStallWatcher?.stallsBetween(from, to) ?: emptyList()
  }

  private fun startProcessStallWatcher() {
    val watcher = ProcessStallWatcher(
      sliceMs = Registry.intValue("performance.watcher.stall.slice.ms", 250).toLong().coerceAtLeast(10),
      slicesPerTick = Registry.intValue("performance.watcher.stall.slices.per.tick", 4).coerceAtLeast(1),
      reportThresholdMs = Registry.intValue("performance.watcher.stall.report.threshold.ms", 1000).toLong().coerceAtLeast(1),
    )
    processStallWatcher = watcher
    @OptIn(DelicateCoroutinesApi::class)
    coroutineScope.launchWithSafeContext(CoroutineName("Process stall watcher") + blockingDispatcher) {
      watcher.run()
    }
  }

  private suspend fun asyncInit() {
    runCatching {
      reportCrashesIfAny()
    }.getOrLogException(LOG)

    withContext(Dispatchers.IO) {
      cleanOldFiles(logDir, 0)
    }

    if (ApplicationInfoImpl.getShadowInstance().isEAP) {
      coroutineScope.launch {
        val reasonableThreadPoolSize = ApplicationManager.getApplication().serviceAsync<RegistryManager>()
          .get("reasonable.application.thread.pool.size")
        val service = AppExecutorUtil.getAppScheduledExecutorService() as AppScheduledExecutorService
        val allAvailableProcessors = Runtime.getRuntime().availableProcessors()
        service.setNewThreadListener { _, _ ->
          val executorSize = service.backendPoolExecutorSize
          if (executorSize > reasonableThreadPoolSize.asInteger() + allAvailableProcessors) {
            // if this listener is called on EDT, then thread dump collection leads to a freeze
            @OptIn(DelicateCoroutinesApi::class)
            launch(blockingDispatcher) {
              val message = "Too many threads: $executorSize created in the global Application pool. " +
                            "($reasonableThreadPoolSize, available processors: $allAvailableProcessors)"
              val file = dumpThreads(pathPrefix = "newPooledThread/", appendMillisecondsToFileName = true, contentsPrefix = message, stripDump = true)
              LOG.info(message + if (file == null) "" else "; thread dump is saved to '$file'")
            }
          }
        }
      }
    }
  }

  override suspend fun processUnfinishedFreeze(consumer: suspend (Path, Int) -> Unit) {
    LOG.debug("Looking for unfinished freeze dumps in $logDir")

    val files = try {
      withContext(Dispatchers.IO) {
        Files.newDirectoryStream(logDir) { it.fileName.toString().startsWith(THREAD_DUMPS_PREFIX) }.use { it.sorted() }
      }
    }
    catch (_: NoSuchFileException) {
      return
    }

    for (file in files) {
      val marker = file.resolve(DURATION_FILE_NAME)
      try {
        val duration = withContext(Dispatchers.IO) {
          if (Files.exists(marker)) {
            val duration = Files.readString(marker).toIntOrNull()
            Files.deleteIfExists(marker)
            duration
          }
          else {
            null
          }
        } ?: continue
        consumer(file, duration)
      }
      catch (_: Exception) {
        currentCoroutineContext().ensureActive()
      }
    }
  }

  @Suppress("SameParameterValue")
  private suspend fun samplePerformance(samplingIntervalMs: Long) {
    val current = System.nanoTime()
    var diffMs = TimeUnit.NANOSECONDS.toMillis(current - lastSampling) - samplingIntervalMs
    lastSampling = current

    // an unexpected delay of 3 seconds is considered as several delays: of 3, 2 and 1 seconds, because otherwise
    // this background thread would be sampled 3 times.
    while (diffMs >= 0) {
      generalApdex = generalApdex.withEvent(TOLERABLE_LATENCY, diffMs)
      diffMs -= samplingIntervalMs
    }
    jitWatcher.checkJitState()
    LOG.trace("Scheduling EDT sample")
    val freezePopupStampBeforeMeasurement = SuvorovProgress.currentFreezePopupStamp()
    val latencyMs = withContext(RawSwingDispatcher) {
      LOG.trace("Processing EDT sample")
      TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - current)
    }
    val freezePopupStampAfterMeasurement = SuvorovProgress.currentFreezePopupStamp()
    swingApdex = swingApdex.withEvent(TOLERABLE_LATENCY, latencyMs)

    val data = FreezeListener.UiLagData(latencyMs, freezePopupStampAfterMeasurement.wasShownSince(freezePopupStampBeforeMeasurement))
    EP_NAME.forEachExtensionSafeAsync {
      it.uiResponded(data)
    }
  }

  /** for dump files on disk and in EA reports (ms)  */
  override val dumpInterval: Int
    get() {
      val defaultDumpInterval = 5000
      val unresponsive = unresponsiveInterval
      if (unresponsive <= 0) return defaultDumpInterval
      return min(defaultDumpInterval, unresponsive)
    }

  /** to limit the number of dumps and the size of performance snapshot  */
  override val maxDumpDuration: Int
    get() {
      val value = maxDumpDurationLazy.asInteger()
      return if (value <= 0) 0 else value
    }

  override val jitProblem: String?
    get() = jitWatcher.jitProblem

  /** defines the freeze (ms)  */
  override val unresponsiveInterval: Int
    get() {
      val value = edtUnresponsiveIntervalLazy.asInteger()
      return when {
        value <= 0 -> 0
        forceEdtUnresponsiveIntervalLazy.asBoolean() -> value
        else -> value.coerceIn(500, 20000)
      }
    }

  private val pooledUnresponsiveInterval: Int
    get() {
      val value = pooledUnresponsiveIntervalLazy.asInteger()
      return if (value <= 0) 0 else value.coerceIn(500, 180000)
    }

  private val pooledCompensationInterval: Int
    get() {
      val value = pooledCompensationIntervalLazy.asInteger()
      return value.coerceIn(500, 25000)
    }

  private fun calculatePooledUnresponsiveInterval(dumpCount: Int): Int {
    if (dumpCount <= 0) {
      // Don't forget to do thread dump before compensation started
      return if (Registry.`is`("performance.watcher.pooled.compensation.enabled", false)) {
        min(pooledUnresponsiveInterval, pooledCompensationInterval)
      } else {
        pooledUnresponsiveInterval
      }
    }

    val useProgressiveInterval = Registry.`is`("performance.watcher.pooled.progressive.interval", true)
    return when {
      !useProgressiveInterval -> pooledUnresponsiveInterval
      dumpCount < 3 -> pooledUnresponsiveInterval
      else -> pooledUnresponsiveInterval * dumpCount.coerceAtMost(40)
    }
  }

  override fun smokeAndMirrors(name: @NonNls String): AccessToken {
    if (!Registry.`is`("performance.watcher.enable.smoke.and.mirrors.compensation", true)) {
      return AccessToken.EMPTY_ACCESS_TOKEN
    }

    LOG.trace("Entered smokeAndMirrors phase: $name")
    ThreadingAssertions.assertEventDispatchThread()

    val smokedModalityState = LaterInvocator.getCurrentModalityState()
    smokeAndMirrorsModalities += smokedModalityState

    return AccessToken.create {
      LOG.trace("Exited smokeAndMirrors phase: $name")
      ThreadingAssertions.assertEventDispatchThread()

      val removed = smokeAndMirrorsModalities.removeLast()
      LOG.assertTrue(removed === smokedModalityState, "Modality state mismatch: $removed != $smokedModalityState")
    }
  }

  @ApiStatus.Internal
  override fun edtEventStarted() {
    if (isActive && !shouldSkipCurrentEdtEvent()) {
      stopCurrentTaskAndReEmit(FreezeCheckerTask(System.nanoTime()))
    }
  }

  @ApiStatus.Internal
  override fun edtEventFinished() {
    if (isActive && !shouldSkipCurrentEdtEvent()) {
      stopCurrentTaskAndReEmit(null)
    }
  }

  private fun shouldSkipCurrentEdtEvent(): Boolean {
    // the EDT pumps events while it waits for a lock permit; they are not progress of the frozen event
    if (SuvorovProgress.isOnStack()) return true

    if (smokeAndMirrorsModalities.isEmpty()) return false

    // we do not want to report DialogWrapper opened inside 'smokeAndMirrors' frame as a UI freeze
    val currentModality = LaterInvocator.getCurrentModalityState()
    return currentModality.accepts(smokeAndMirrorsModalities.last())
  }

  private fun stopCurrentTaskAndReEmit(task: FreezeCheckerTask?) {
    currentEdtEventChecker?.stop()
    currentEdtEventChecker = task
    check(taskFlow.tryEmit(task))
  }

  override fun dumpThreads(pathPrefix: String, appendMillisecondsToFileName: Boolean, stripDump: Boolean): Path? =
    dumpThreads(pathPrefix, appendMillisecondsToFileName, contentsPrefix = "", stripDump)

  private fun dumpThreads(pathPrefix: String, appendMillisecondsToFileName: Boolean, contentsPrefix: String, stripDump: Boolean): Path? {
    val rawDump = contentsPrefix + ThreadDumper.getThreadDumpInfo(ThreadDumper.getThreadInfos(), stripDump).rawDump
    return dumpThreads(pathPrefix, appendMillisecondsToFileName, rawDump)
  }

  private fun dumpThreads(pathPrefix: String, appendMillisecondsToFileName: Boolean, rawDump: String): Path? {
    var effectivePathPrefix = pathPrefix
    if (!effectivePathPrefix.contains('/')) {
      effectivePathPrefix = "$THREAD_DUMPS_PREFIX$effectivePathPrefix-${formatTime(ideStartTime)}-${buildName()}/"
    }
    else if (!effectivePathPrefix.startsWith(THREAD_DUMPS_PREFIX)) {
      effectivePathPrefix = THREAD_DUMPS_PREFIX + effectivePathPrefix
    }
    val now = ZonedDateTime.now()
    val suffix = if (appendMillisecondsToFileName) "-${now.toInstant().toEpochMilli()}" else ""
    val file = logDir.resolve("$effectivePathPrefix$DUMP_PREFIX${formatTime(now)}$suffix.txt")
    val dir = file.parent

    val memoryUsage = getMemoryUsage()
    if (!memoryUsage.isEmpty()) {
      LOG.info("$memoryUsage while dumping threads to $file")
    }

    try {
      Files.createDirectories(dir)
      Files.writeString(file, rawDump)
    }
    catch (e: IOException) {
      LOG.info("Failed to write the thread dump file", e)
    }
    return file
  }

  private fun getMemoryUsage(): String {
    val rt = Runtime.getRuntime()
    val maxMemory = rt.maxMemory()
    val usedMemory = rt.totalMemory() - rt.freeMemory()
    val freeMemory = maxMemory - usedMemory
    var diagnosticInfo = ""
    if (freeMemory < maxMemory / 5) {
      diagnosticInfo = "High memory usage (free ${freeMemory / 1024 / 1024} of ${maxMemory / 1024 / 1024} MB)"
    }
    val jitProblem = jitProblem
    if (jitProblem != null) {
      if (!diagnosticInfo.isEmpty()) {
        diagnosticInfo += ", "
      }
      diagnosticInfo += jitProblem
    }
    return diagnosticInfo
  }

  override fun clearFreezeStacktraces() {
    coroutineScope.launch {
      currentEdtEventChecker?.stopDumpingAsync()
    }
  }

  private inner class FreezeCheckerTask(private val taskStart: Long) {
    private val startedAt = SystemClock.now()
    private val state = AtomicReference<CheckerState>(CheckerState.CHECKING)

    fun stop() {
      val oldState = state.getAndSet(CheckerState.FINISHED)
      if (oldState is CheckerState.FREEZE_LOGGING) {
        val task = oldState.dumpDask
        stopFreezeReporting(task)
      }
    }

    suspend fun edtFrozen() {
      if (!state.compareAndSet(CheckerState.CHECKING, CheckerState.FREEZE_DETECTED)) {
        return
      }

      // the report start must finish even when a new EDT event cancels this coroutine
      val dumpTask = withContext(NonCancellable) { startFreezeReporting() }

      if (!state.compareAndSet(CheckerState.FREEZE_DETECTED, CheckerState.FREEZE_LOGGING(dumpTask))) {
        stopFreezeReporting(dumpTask)
      }
    }

    suspend fun stopDumpingAsync() {
      val oldState = state.getAndSet(CheckerState.FINISHED)
      if (oldState is CheckerState.FREEZE_LOGGING) {
        val task = oldState.dumpDask
        task.stopAndWait()
        task.waitDumpProcessing()
        // the freeze gets no report; without the marker, the next start does not report it as an unfinished freeze
        cleanup(logDir.resolve(task.freezeFolder))
        EP_NAME.forEachExtensionSafeAsync {
          it.uiFreezeAbandoned(task.freeze)
        }
      }
    }

    @Suppress("BlockingMethodInNonBlockingContext")
    private suspend fun startFreezeReporting(): PerformanceWatcherSamplingTask {
      val freezeFolder = "${THREAD_DUMPS_PREFIX}freeze-${formatTime(ZonedDateTime.now())}-${buildName()}"
      val reportDir = logDir.resolve(freezeFolder)
      Files.createDirectories(reportDir)
      val freeze = FreezeSession(freezeIds.incrementAndGet(), reportDir, startedAt)

      try {
        EP_NAME.forEachExtensionSafeAsync {
          it.uiFreezeStarted(freeze, coroutineScope)
        }

        val dumpTask = PerformanceWatcherSamplingTask(freeze, freezeFolder, taskStart)
        publisher?.uiFreezeStarted(reportDir)

        return dumpTask
      }
      catch (e: Throwable) {
        deleteEmptyDirectory(reportDir)
        throw e
      }
    }

    private fun stopFreezeReporting(task: PerformanceWatcherSamplingTask) {
      val taskStop = System.nanoTime()
      coroutineScope.launch {
        task.stop()

        val durationMs = TimeUnit.MILLISECONDS.convert(taskStop - taskStart, TimeUnit.NANOSECONDS)

        val freezeFolder = task.freezeFolder
        val freezeDir = logDir.resolve(freezeFolder)

        EP_NAME.forEachExtensionSafeAsync {
          it.uiFreezeFinished(task.freeze, durationMs)
        }
        publisher?.uiFreezeFinished(durationMs, freezeDir)

        val reportDir = postProcessReportFolder(durationMs, task, logDir.resolve(freezeFolder), logDir)

        EP_NAME.forEachExtensionSafeAsync {
          it.uiFreezeRecorded(task.freeze, durationMs, reportDir)
        }
      }
    }
  }

  @OptIn(DelicateCoroutinesApi::class)
  inner class PerformanceWatcherSamplingTask(
    @JvmField val freeze: FreezeSession,
    @JvmField val freezeFolder: String,
    private val taskStart: Long,
  ) :
    SamplingTask(dumpInterval, maxDumpDuration, coroutineScope) {

    private val dumpTasks: MutableList<Job> = ContainerUtil.createConcurrentList()
    private val folderWrites = FreezeFolderWrites()
    var threadInfos: UList<Array<ThreadInfo>> = UList()
      private set

    init {
      job.start()
    }

    override suspend fun processDumpedThreads(infos: Array<ThreadInfo>, sample: SamplePoint) {
      // the processing below may start much later; the counters must describe the moment of the thread infos
      val eventQueue = IdeEventQueue.getInstance()
      val postedEventCount = eventQueue.getPostedEventCount()
      val returnedEventCount = eventQueue.getReturnedEventCount()
      // finish processing even after the freeze end
      val processingTask = coroutineScope.launch(CoroutineName("async freeze dumper") + blockingDispatcher) {
        val rawDump = if (Registry.`is`("performance.watcher.parallel.coroutine.dumps", false)) {
          ThreadDumper.getThreadDumpInfo(infos, true)
        }
        else {
          coroutineDumpGate.withSlot { holdsSlot ->
            val dump = ThreadDumper.getThreadDumpInfo(infos, true, holdsSlot)
            if (holdsSlot) dump else ThreadDump(dump.rawDump + SKIPPED_COROUTINE_DUMP_NOTE, dump.edtStackTrace, dump.threadInfos)
          }
        }
        val dump = EventCountDumper.addEventCountersTo(rawDump, postedEventCount, returnedEventCount)
        dumpedThreads(dump)
      }
      dumpTasks += processingTask
      // don't schedule yet another thread dump - wait for completion
      processingTask.join()
    }

    @Suppress("BlockingMethodInNonBlockingContext")
    private suspend fun dumpedThreads(threadDump: ThreadDump) {
      // the listeners write into the folder too, so they run under the same guard
      folderWrites.writeIfOpen {
        threadInfos = threadInfos.add(threadDump.threadInfos)

        val file = dumpThreads(pathPrefix = "$freezeFolder/", appendMillisecondsToFileName = false, rawDump = threadDump.rawDump)
                   ?: return@writeIfOpen
        try {
          val durationInSeconds = TimeUnit.SECONDS.convert(System.nanoTime() - taskStart, TimeUnit.NANOSECONDS)
          val parent = file.parent
          Files.createDirectories(parent)
          Files.writeString(parent.resolve(DURATION_FILE_NAME), durationInSeconds.toString())

          EP_NAME.forEachExtensionSafeAsync {
            it.dumpedThreads(freeze, file, threadDump)
          }

          currentCoroutineContext().ensureActive()
          publisher?.dumpedThreads(file, threadDump)
        }
        catch (e: IOException) {
          LOG.info("Failed to write the duration file", e)
        }
      }
    }

    suspend fun waitDumpProcessing() {
      job.join()
      dumpTasks.joinAll()
    }

    /**
     * Lets no dump write into the freeze folder anymore, before the folder is moved or deleted.
     * With [cancelDumpProcessing], the unfinished dump processing also stops at its next suspension point.
     */
    suspend fun closeFolder(cancelDumpProcessing: Boolean) {
      if (cancelDumpProcessing) {
        dumpTasks.forEach { it.cancel() }
      }
      folderWrites.close()
    }
  }

  override fun newSnapshot(): Snapshot = SnapshotImpl(this)

  private class SnapshotImpl(private val watcher: PerformanceWatcherImpl) : Snapshot {
    private val startGeneralSnapshot = watcher.generalApdex
    private val startSwingSnapshot = watcher.swingApdex
    private val startMillis = System.currentTimeMillis()

    override fun logResponsivenessSinceCreation(activityName: @NonNls String) {
      logResponsivenessSinceCreation(activityName, null)
    }

    override fun logResponsivenessSinceCreation(activityName: @NonNls String, spanName: String?) {
      LOG.info(getLogResponsivenessSinceCreationMessage(activityName, spanName))
    }

    override fun getLogResponsivenessSinceCreationMessage(activityName: @NonNls String): String =
      getLogResponsivenessSinceCreationMessage(activityName, null)

    override fun getLogResponsivenessSinceCreationMessage(activityName: @NonNls String, spanName: String?): String {
      val currentTime = System.currentTimeMillis()
      if (spanName != null) {
        TelemetryManager.getTracer(Scope("PerformanceWatcher"))
          .spanBuilder(spanName)
          .setStartTimestamp(startMillis, TimeUnit.MILLISECONDS)
          .startSpan()
          .end(currentTime, TimeUnit.MILLISECONDS)
      }
      return "$activityName took ${currentTime - startMillis}ms; general responsiveness: ${
        watcher.generalApdex.summarizePerformanceSince(startGeneralSnapshot)
      }; EDT responsiveness: ${watcher.swingApdex.summarizePerformanceSince(startSwingSnapshot)}"
    }
  }
}

private suspend fun <T : Any> ExtensionPointName<T>.forEachExtensionSafeAsync(apply: suspend (listener: T) -> Unit) {
  for (listener in extensionList) {
    try {
      apply(listener)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Exception during extension point call", e)
    }
  }
}

private class CoroutineDispatcherWatcher(
  private val dispatcher: CoroutineDispatcher,
  private val coroutineScope: CoroutineScope,
  getUnresponsiveIntervalMs: (dumpCount: Int) -> Int,
  compensationIntervalMs: Int,
) {
  @Volatile
  private var lastSample: ComparableTimeMark = SystemClock.now()

  private val threadDumper = PooledThreadDumper(dispatcher, getUnresponsiveIntervalMs)

  private val parallelismCompensator = ParallelismCompensator(
    pool = DefaultCompensatablePool(
      dispatcher = dispatcher,
      getLastSample = { lastSample },
      unresponsiveIntervalMs = compensationIntervalMs.toLong(),
    ),
    maxGrantsAllowed = Registry.intValue("performance.watcher.pooled.compensation.max.grants", 100).coerceAtLeast(1),
    baseChecksForRevoke = Registry.intValue("performance.watcher.pooled.compensation.checks.for.revoke", 5).coerceAtLeast(1),
    minConsecutiveChecksToConfirmRevoke = Registry.intValue("performance.watcher.pooled.compensation.checks.to.confirm.revoke", 3)
      .coerceAtLeast(1),
  )

  fun watchDispatcher() {
    val samplingJob = startPooledThreadSampling()
    val threadWatcherJob = if (Registry.`is`("performance.watcher.pooled.dump.threads.enabled")) {
      startPooledThreadWatcher()
    } else {
      null
    }
    if (Registry.`is`("performance.watcher.pooled.compensation.enabled")) {
      parallelismCompensator.start()
    }
    samplingJob.invokeOnCompletion { parallelismCompensator.shutdown(); threadWatcherJob?.cancel() }
  }

  private fun startPooledThreadSampling(): Job {
    LOG.debug("$dispatcher thread sampling started")
    return coroutineScope.launchWithSafeContext(CoroutineName("$dispatcher sampling") + dispatcher) {
      try {
        while (true) {
          SystemClock.delay(pooledSamplingInterval.milliseconds)
          lastSample = SystemClock.now()
        }
      }
      finally {
        LOG.debug("$dispatcher sampling stopped")
      }
    }
  }

  private fun startPooledThreadWatcher(): Job {
    LOG.debug("$dispatcher thread watcher started")
    @Suppress("OPT_IN_USAGE")
    return coroutineScope.launchWithSafeContext(CoroutineName("$dispatcher watcher") + blockingDispatcher) {
      try {
        while (true) {
          val beforeSleep = SystemClock.now()
          SystemClock.delay(pooledSamplingInterval.milliseconds)
          val oversleptMs = ((SystemClock.now() - beforeSleep).inWholeMilliseconds - pooledSamplingInterval).coerceAtLeast(0)
          // Skip the check if the thread overslept too much to avoid false positives when the host is overloaded.
          // This check provides an estimate, not 100% accuracy.
          if (oversleptMs <= pooledSamplingInterval / 2) {
            threadDumper.dumpThreadsIfNeeded(lastSample, oversleptMs)
          }
        }
      }
      finally {
        LOG.debug("$dispatcher watcher stopped")
      }
    }
  }
}

private fun CoroutineScope.launchWithSafeContext(context: CoroutineContext, block: suspend () -> Unit): Job {
  // See IJPL-234553
  // We keep the Job from application scope to get cancellation, but strip everything else that might influence the coroutine execution
  val effectiveContext = context + coroutineContext[Job]!!
  @Suppress("OPT_IN_USAGE")
  return GlobalScope.launch(effectiveContext) {
    block()
  }
}

/**
 * @param clock the time sources used to measure unresponsiveness; tests replace it with a fake clock to simulate a stall
 * @param maxDumps reads the dump limit; tests replace it to avoid the registry
 * @param dumpThreads saves a thread dump and returns its path; tests replace it to record the call
 * @param warn writes the exhaustion warning; tests replace it to capture the message
 */
internal class PooledThreadDumper(
  private val dispatcher: CoroutineDispatcher,
  private val getUnresponsiveIntervalMs: (dumpCount: Int) -> Int,
  private val clock: ProcessClock = SystemClock,
  private val maxDumps: () -> Int = { Registry.intValue("performance.watcher.pooled.maximum.dumps", 10) },
  private val dumpThreads: () -> Path? = { PerformanceWatcher.getInstance().dumpThreads("$dispatcher", true, true) },
  private val warn: (String) -> Unit = { LOG.warn(it) },
) {
  private var reportedDumpsCount = 0
  private var lastReported = clock.now()

  fun dumpThreadsIfNeeded(lastSample: ComparableTimeMark, oversleptMs: Long) {
    // Add the overslept time to the unresponsiveness threshold to handle stalled processes.
    val unresponsiveIntervalMs = getUnresponsiveIntervalMs(reportedDumpsCount) + oversleptMs
    val unresponsiveMs = (clock.now() - lastSample).inWholeMilliseconds
    if (unresponsiveMs <= unresponsiveIntervalMs ||
        (clock.now() - lastReported).inWholeMilliseconds <= unresponsiveIntervalMs) {
      return
    }

    val message = "Thread pool exhaustion: $dispatcher is not responding for $unresponsiveMs ms (threshold: $unresponsiveIntervalMs ms)."
    val maxDumps = maxDumps()
    if (reportedDumpsCount < maxDumps || maxDumps == -1) {
      val file = dumpThreads()
      warn(message + if (file == null) "" else " Thread dump is saved to '$file'")
    }
    else {
      warn(message)
    }

    lastReported = clock.now()
    reportedDumpsCount++
  }
}

@Suppress("BlockingMethodInNonBlockingContext")
private suspend fun postProcessReportFolder(durationMs: Long, task: PerformanceWatcherSamplingTask, dir: Path, logDir: Path): Path? {
  if (Files.notExists(dir)) {
    task.closeFolder(cancelDumpProcessing = true)
    return null
  }

  LOG.debug { "Awaiting the $dir dumping tasks to finish" }
  val processed = withTimeoutOrNull(DUMP_PROCESSING_TIMEOUT) { task.waitDumpProcessing() } != null
  if (!processed) {
    // a hung dump must not hold back the report forever; the report uses the dumps processed so far
    LOG.warn("The thread dumps of $dir were not processed in $DUMP_PROCESSING_TIMEOUT")
  }
  // a dump that ends later must not create the folder again after it is moved or deleted below
  task.closeFolder(cancelDumpProcessing = !processed)

  if (task.threadInfos.asIterable().none()) {
    // the freeze ended before the first thread dump; a report without a dump is misleading
    NioFiles.deleteRecursively(dir)
    LOG.info("UI was frozen for ${durationMs}ms, the freeze ended before the first thread dump, $dir is deleted")
    return null
  }

  cleanup(dir)
  var reportDir = logDir.resolve("${dir.name}${getFreezePlaceSuffix(task)}-${TimeUnit.MILLISECONDS.toSeconds(durationMs)}sec")
  try {
    Files.move(dir, reportDir)
  }
  catch (e: IOException) {
    LOG.warn("Unable to create freeze folder $reportDir", e)
    reportDir = dir
  }

  val message = "UI was frozen for ${durationMs}ms, details saved to $reportDir"

  if (DebugAttachDetector.isAttached()) {
    // so freezes produced by standing at breakpoint are not reported as exceptions
    LOG.info(message)
  }
  else if (ApplicationManagerEx.isInIntegrationTest()) {
    LOG.error(message)
  }
  else {
    LOG.warn(message)
  }

  return reportDir
}

private fun getFreezePlaceSuffix(task: PerformanceWatcherSamplingTask): String {
  var stacktraceCommonPart: List<StackTraceElement>? = null
  for (info in task.threadInfos.asIterable()) {
    val edt = info.firstOrNull(ThreadDumper::isEDT) ?: continue
    val edtStack = edt.stackTrace ?: continue
    stacktraceCommonPart = if (stacktraceCommonPart == null) {
      edtStack.toList()
    }
    else {
      getStacktraceCommonPart(stacktraceCommonPart, edtStack)
    }
  }

  if (stacktraceCommonPart.isNullOrEmpty()) {
    return ""
  }

  val element = stacktraceCommonPart.first()
  return "-${sanitizeFileName(StringUtilRt.getShortName(element.className))}.${sanitizeFileName(element.methodName)}"
}

/**
 * Abstracts the pool being watched by [ParallelismCompensator] so the compensation algorithm can be tested
 * without a real dispatcher or real time passing.
 *
 * Implementations should override [toString] to identify the pool, since [ParallelismCompensator] uses it to
 * name its watcher thread and log messages.
 */
internal interface CompensatablePool {
  /** Waits at least [timeMs] and reports whether the pool was responsive during that interval. */
  fun waitForStatus(timeMs: Long): Boolean

  /**
   * Grants one extra unit of parallelism to the pool for the duration of [block], if possible.
   * [block] runs only when the grant actually succeeded; the extra unit is released once [block] returns.
   */
  fun withGrantedParallelism(block: () -> Unit)
}

/**
 * Default [CompensatablePool] implementation that detects starvation in a dispatcher pool and temporarily increases
 * its parallelism when needed.
 *
 *
 * @param dispatcher the dispatcher whose pool is monitored
 * @param getLastSample returns the point of [clock] at the latest successful dispatcher health check.
 * This reuses the existing health check coroutine managed by [CoroutineDispatcherWatcher] instead of submitting
 * a separate probe coroutine.
 * @param unresponsiveIntervalMs the interval, in milliseconds, after which the pool is considered unresponsive
 * @param clock the time sources used to measure the wait; tests replace it with a fake clock to simulate a stall
 */
internal class DefaultCompensatablePool(
  private val dispatcher: CoroutineDispatcher,
  private val getLastSample: () -> ComparableTimeMark,
  private val unresponsiveIntervalMs: Long,
  private val clock: ProcessClock = SystemClock,
) : CompensatablePool {
  override fun waitForStatus(timeMs: Long): Boolean {
    // This function checks the pool's health using `getLastSample`. The health check coroutine is managed by
    // [CoroutineDispatcherWatcher].
    //
    // Using an empty coroutine as a probe would cause canceled probe coroutines to accumulate in a starved pool's queue.
    // Cancelling a coroutine before it starts does not remove it from the queue; it is removed only when a worker dequeues it.
    // When the pool is starved, no worker is available to drain these canceled probes.

    while (true) {
      val beforeSleep = clock.now()
      clock.sleep(timeMs.milliseconds)
      val now = clock.now()
      val overslept = ((now - beforeSleep).inWholeMilliseconds - timeMs).coerceAtLeast(0)
      if (overslept <= timeMs / 2) {
        // Avoid granting parallelism when the host is overloaded:
        // * Skip the check if the thread overslept too much.
        // * Add the overslept time to the unresponsiveness threshold to handle stalled processes.
        // This check provides an estimate, not 100% accuracy.
        return (now - getLastSample()).inWholeMilliseconds < unresponsiveIntervalMs + overslept
      }
    }
  }

  override fun withGrantedParallelism(block: () -> Unit) {
    with(IntelliJCoroutinesFacade) {
      dispatcher.withGrantedParallelism {
        // Ignore unsuccessful grants to increase next timeout
        block()
      }
    }
  }

  override fun toString(): String = dispatcher.toString()
}

/**
 * Decides when [pool] needs additional parallelism and when it can release it.
 *
 * Run [parallelismCompensationLoop] on a dedicated [Thread].
 * Each recursive call represents one currently granted unit: [parallelismCompensationLoop] recurses one level
 * deeper every time it grants a unit, and returns to release it. The thread's stack depth therefore shows the
 * current compensation level in a thread dump.
 */
internal class ParallelismCompensator(
  private val pool: CompensatablePool,
  private val maxGrantsAllowed: Int,
  private val baseChecksForRevoke: Int,
  private val minConsecutiveChecksToConfirmRevoke: Int,
  private val samplingIntervalMs: Long = pooledSamplingInterval,
) {
  private val watcherExecutor = ConcurrencyUtil.newSingleThreadExecutor("$pool thread starvation compensation watcher")

  fun start() {
    // It is possible to implement parallelism compensation using coroutines, but it is favorable that
    // information about added parallelism is directly visible in the thread dump: there is a dedicated thread, and the stack trace shows
    // how many threads were added: every withGrantedParallelism in the stack trace means an additional thread.
    // This is also one of the reasons why `parallelismCompensationLoop` is implemented with recursion
    LOG.debug("$pool parallelism-compensation thread started")
    watcherExecutor.execute {
      try {
        parallelismCompensationLoop()
      }
      catch (_: InterruptedException) {
        // expected: watcherExecutor.shutdownNow() interrupts this thread on scope cancellation
      }
      finally {
        LOG.debug("$pool parallelism-compensation thread stopped")
      }
    }
  }

  fun shutdown(): List<Runnable> = watcherExecutor.shutdownNow()

  internal enum class ProbeResult { ALIVE, STALLED }

  /**
   * Repeatedly checks the pool's status until either [requestedSuccess] consecutive checks report it alive,
   * or [requestedFails] consecutive checks report it stalled.
   */
  internal fun probe(requestedSuccess: Int = baseChecksForRevoke, requestedFails: Int = 1): ProbeResult {
    var success = 0
    var fails = 0
    while (true) {
      val alive = pool.waitForStatus(samplingIntervalMs)
      if (alive) {
        success++
        fails = 0
        if (success >= requestedSuccess) return ProbeResult.ALIVE
      }
      else {
        success = 0
        fails++
        if (fails >= requestedFails) return ProbeResult.STALLED
      }
    }
  }

  /**
   * To avoid over-flooding the pool with threads, each additional grant requires a proportionally longer stall:
   * [requestedFails] doubles on every recursive descent. If no starvation is detected, the pool gradually
   * returns to the initial parallelism -- one grant is released (the call returns) per successful [probe].
   *
   * To avoid a flapping problem (revoking a unit directly leads to starvation again), revoking is done through
   * a revoke attempt: if starvation is detected right after a revoke, the unit is immediately re-granted, no
   * matter how many units were already granted, and the next revoke attempt requires a doubled streak of
   * successful checks.
   */
  internal fun parallelismCompensationLoop(requestedSuccess: Int = baseChecksForRevoke, requestedFails: Int = 1, depth: Int = 0) {
    while (true) {
      val status = probe(requestedSuccess, requestedFails)
      when (status) {
        ProbeResult.ALIVE -> {
          // Nothing to release at the base level -- keep monitoring. A granted level (depth > 0) is released by
          // returning, which unwinds the `withGrantedParallelism` block that called into this recursive frame.
          if (depth > 0) {
            LOG.warn("$pool: responsive for long enough -- revoking parallelism (granted: $depth -> ${depth - 1})")
            return
          }
        }
        ProbeResult.STALLED -> {
          if (depth >= maxGrantsAllowed) continue
          var recovered = false
          var requestedSuccessForRecover = requestedSuccess
          // There is flapping situation possible:
          // 1 granted thread fixes starvation -> so it has to be taken out -> and starvation again
          // To cope with it revoking is done through a fast health check: if at least one failure happened grant parallelism back
          // Also increase the amount of successful check needed to longer stay in responsive state
          while (!recovered) {
            LOG.warn("$pool: unresponsive for too long -- requesting additional parallelism (granted: $depth -> ${depth + 1})")
            pool.withGrantedParallelism {
              parallelismCompensationLoop(requestedSuccessForRecover,
                                          (requestedFails * 2).coerceAtMost(MAXIMUM_REQUESTED_CHECKS),
                                          depth + 1)
            }
            requestedSuccessForRecover = (requestedSuccessForRecover * 2).coerceAtMost(MAXIMUM_REQUESTED_CHECKS)
            recovered = probe(minConsecutiveChecksToConfirmRevoke, 1) == ProbeResult.ALIVE
          }
        }
      }
    }
  }
}

@Suppress("BlockingMethodInNonBlockingContext")
private suspend fun reportCrashesIfAny() {
  val systemDir = Path.of(PathManager.getSystemPath())
  val appInfoFile = systemDir.resolve(APP_INFO_FILE_NAME)
  val pidFile = systemDir.resolve(PID_FILE_NAME)
  // TODO: check JRE in application info, not the current
  // Only report if on JetBrains jre
  if (SystemInfo.isJetBrainsJvm && Files.isRegularFile(appInfoFile) && Files.isRegularFile(pidFile)) {
    val crashInfo = withContext(Dispatchers.IO) {
      val pid = Files.readString(pidFile)
      val appInfoFileLastModified = Files.getLastModifiedTime(appInfoFile).toMillis()
      collectCrashInfo(pid, appInfoFileLastModified)
    }
    if (crashInfo != null) {
      val attachments = mutableListOf<Attachment>()

      if (crashInfo.jvmCrashContent != null) {
        IdeaFreezeReporter.checkProfilerCrash(crashInfo.jvmCrashContent)
        attachments += Attachment("crash.txt", crashInfo.jvmCrashContent).also { it.isIncluded = true }
      }

      // include plugin list
      attachments += Attachment(
        "plugins.txt",
        PluginManagerCore.loadedPlugins.asSequence()
          .filter { !it.isBundled && !PluginManagerCore.isUpdatedBundledPlugin(it) }
          .map(::getPluginInfoByDescriptor)
          .filter(PluginInfo::isSafeToReport)
          .joinToString(separator = "\n", "Extra plugins:\n") { "${it.id} (${it.version})" }
      ).also { it.isIncluded = true }

      if (crashInfo.extraJvmLog != null) {
        // Detect crashes caused by OOME
        if (crashInfo.extraJvmLog.contains("java.lang.OutOfMemoryError: Java heap space")) {
          LowMemoryNotifier.showNotificationFromCrashAnalysis()
        }
        attachments += Attachment("jbr_err.txt", crashInfo.extraJvmLog).also { it.isIncluded = true }
      }

      if (crashInfo.osCrashContent != null) {
        attachments += Attachment("process_crash.txt", crashInfo.osCrashContent).also { it.isIncluded = true }
      }

      val message = crashInfo.jvmCrashContent?.substringBefore("---------------  P R O C E S S  ---------------")
                    ?: crashInfo.extraJvmLog
                    ?: crashInfo.osCrashContent
                    ?: "<no crash info retrieved>" // actually should never happen, but it's better than throwing, at least attachments are reported
      val event = LogMessage(JBRCrash(), message, attachments)
      event.appInfo = Files.readString(appInfoFile)

      MessagePool.getInstance().addErrorMessage(event)
      LifecycleUsageTriggerCollector.onCrashDetected()
    }
  }

  withContext(Dispatchers.IO) {
    IdeaFreezeReporter.saveAppInfo(appInfoFile, overwrite = true)
    Files.createDirectories(pidFile.parent)
    Files.writeString(pidFile, ProcessHandle.current().pid().toString())
  }
}

internal val MacOSDiagnosticReportDirectories: List<String>
  get() = listOf(
    SystemProperties.getUserHome() + "/Library/Logs/DiagnosticReports",
    SystemProperties.getUserHome() + "/Library/Logs/DiagnosticReports/Retired",
  )

private const val CRASH_MAX_SIZE = 5 * FileUtilRt.MEGABYTE

/**
 * Reads a crash file as text. A crash file can hold a byte sequence that is not valid UTF-8, so this function
 * replaces each such sequence with the replacement character. [Files.readString] throws on such a sequence.
 */
private fun readCrashFileText(file: Path): String = String(Files.readAllBytes(file), Charsets.UTF_8)

/** Logs a failure of a crash report collection as a warning. A crash report is optional data, so a failure is not an error. */
private fun <T> Result<T>.getOrLogWarning(message: String): T? = getOrHandleException { LOG.warn(message, it) }

private data class CrashInfo(val jvmCrashContent: String?, val extraJvmLog: String?, val osCrashContent: String?)

private fun collectCrashInfo(pid: String, lastModified: Long): CrashInfo? {
  val javaCrashContent = runCatching {
    val crashFiles = Path.of(SystemProperties.getUserHome()).useDirectoryEntries { entries -> entries
      .filter { it.name.startsWith("java_error_in") && it.name.endsWith("${pid}.log") && it.isRegularFile() && it.getLastModifiedTime().toMillis() > lastModified }
      .toList()
    }
    crashFiles.firstNotNullOfOrNull { file ->
      if (file.fileSize() > CRASH_MAX_SIZE) {
        LOG.info("Crash file $file is too big to report")
        return@firstNotNullOfOrNull null
      }
      return@firstNotNullOfOrNull readCrashFileText(file)
    }
  }.getOrLogWarning("failed to read the JVM crash file")

  // TODO: maybe we need to notify the user
  // see https://youtrack.jetbrains.com/issue/IDEA-258128
  if (javaCrashContent != null && javaCrashContent.contains("fuck_the_regulations")) {
    return null
  }

  val jbrErrContent = runCatching {
    findExtraLogFile(pid, lastModified)?.let { readCrashFileText(it) }
  }.getOrLogWarning("failed to read the extra JVM log file")

  val osCrashContent = runCatching {
    if (!SystemInfoRt.isMac) return@runCatching null
    for (reportsDir in MacOSDiagnosticReportDirectories) {
      val reportFiles = Path.of(reportsDir)
        .takeIf(Files::isDirectory)
        ?.useDirectoryEntries { entries -> entries
        .filter { it.name.endsWith(".ips") && it.isRegularFile() && it.getLastModifiedTime().toMillis() > lastModified }
        .toList()
      }
      val osCrashContent = reportFiles?.firstNotNullOfOrNull { file ->
        if (file.fileSize() > CRASH_MAX_SIZE) {
          LOG.info("OS crash file $file is too big to process or report")
          return@firstNotNullOfOrNull null
        }
        // https://developer.apple.com/documentation/xcode/interpreting-the-json-format-of-a-crash-report
        val content = readCrashFileText(file)
        if (!content.contains(pid)) return@firstNotNullOfOrNull null // certainly not our crash report
        try {
          val jsonObjects = content.splitToSequence("\r\n", "\n", "\r", limit = 2).toList()
          check(jsonObjects.size == 2) { content }
          val (metadata, report) = jsonObjects.map(Json::parseToJsonElement)
          metadata as JsonObject
          report as JsonObject
          if (metadata["bug_type"] == JsonPrimitive("309") && report["pid"] == JsonPrimitive(pid.toInt())) {
            return@firstNotNullOfOrNull content
          }
        }
        catch (e: Exception) {
          LOG.warn("failed to process macOS diagnostic report $file", e)
        }
        null
      }
      if (osCrashContent != null) return@runCatching osCrashContent
    }
    return@runCatching null // not found
  }.getOrLogWarning("failed to read a macOS diagnostic report")

  return if (javaCrashContent != null || jbrErrContent != null || osCrashContent != null) CrashInfo(javaCrashContent, jbrErrContent, osCrashContent) else null
}

private fun findExtraLogFile(pid: String, lastModified: Long): Path? {
  if (!SystemInfo.isMac) {
    return null
  }

  val logFileName = "jbr_err_pid$pid.log"
  return sequenceOf(Path.of(SystemProperties.getUserHome(), logFileName), Path.of(logFileName))
    .firstOrNull { file ->
      file.basicAttributesIfExists()?.let {
        it.isRegularFile && it.lastModifiedTime().toMillis() > lastModified
      } ?: false
    }
}

private val publisher: IdePerformanceListener?
  get() {
    val app = ApplicationManager.getApplication()
    return if (app == null || app.isDisposed) null else app.messageBus.syncPublisher(IdePerformanceListener.TOPIC)
  }

private fun cleanOldFiles(dir: Path, level: Int) {
  val children = try {
    Files.newDirectoryStream(dir) { level > 0 || it.fileName.toString().startsWith(THREAD_DUMPS_PREFIX) }.use { it.sorted() }
  }
  catch (_: NoSuchFileException) {
    return
  }

  for ((i, child) in children.withIndex()) {
    if (i < (children.size - 100) || ageInDays(child) > 10) {
      NioFiles.deleteRecursively(child)
    }
    else if (level < 3 && Files.isDirectory(child)) {
      cleanOldFiles(dir = child, level = level + 1)
    }
  }
}

private fun ageInDays(file: Path): Long =
  (System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis()).toDuration(DurationUnit.MILLISECONDS).inWholeDays

/** for [PerformanceListener.uiResponded] events (ms)  */
private const val edtSamplingInterval = 1000L
private const val pooledSamplingInterval = 1000L

private fun buildName(): String = ApplicationInfo.getInstance().build.asString()

private val dateFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

private fun formatTime(time: ZonedDateTime): String = dateFormat.format(time)

private fun cleanup(dir: Path) {
  Files.deleteIfExists(dir.resolve(DURATION_FILE_NAME))
}

/** Deletes [dir] when it is empty. A non-empty directory stays, because a freeze profiler can already have written to it. */
private fun deleteEmptyDirectory(dir: Path) {
  try {
    Files.deleteIfExists(dir)
  }
  catch (_: IOException) {
  }
}

internal fun getStacktraceCommonPart(commonPart: List<StackTraceElement>, stackTraceElements: Array<StackTraceElement>): List<StackTraceElement> {
  var i = 0
  while (i < commonPart.size && i < stackTraceElements.size) {
    val el1 = commonPart[commonPart.size - i - 1]
    val el2 = stackTraceElements[stackTraceElements.size - i - 1]
    if (!compareStackTraceElements(el1, el2)) {
      return commonPart.subList(commonPart.size - i, commonPart.size)
    }
    i++
  }
  return commonPart
}

// same as java.lang.StackTraceElement.equals, but do not care about the line number
internal fun compareStackTraceElements(el1: StackTraceElement, el2: StackTraceElement): Boolean =
  el1 === el2 || el1.className == el2.className && el1.methodName == el2.methodName && el1.fileName == el2.fileName

@Suppress("ClassName")
private sealed interface CheckerState {
  object CHECKING : CheckerState
  object FREEZE_DETECTED : CheckerState
  class FREEZE_LOGGING(val dumpDask: PerformanceWatcherSamplingTask) : CheckerState
  object FINISHED : CheckerState
}
