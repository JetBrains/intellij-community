// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.diagnostic.ITNProxy.appInfoString
import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginUtil
import com.intellij.idea.AppMode
import com.intellij.idea.IdeaLogger
import com.intellij.internal.DebugAttachDetector
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.fs.EelFiles
import com.intellij.util.SmartList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.lang.management.ThreadInfo
import java.nio.file.Files
import java.nio.file.Path
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.name
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.milliseconds

private val FREEZE_NOTIFIER_EP: ExtensionPointName<FreezeNotifier> = ExtensionPointName("com.intellij.diagnostic.freezeNotifier")

private val LOG = fileLogger()

@Suppress("UseOptimizedEelFunctions")
internal class IdeaFreezeReporter : FreezeListener {
  /** Freezes may overlap, so each one keeps its own sampler, dumps, and telemetry. */
  private val freezes = ConcurrentHashMap<FreezeSession, FreezeReportState>()

  @Volatile
  private var appClosing = false

  init {
    val app = ApplicationManager.getApplication()
    if (app.isUnitTestMode || app.isHeadlessEnvironment) {
      throw ExtensionNotApplicableException.create()
    }

    if (!DEBUG && (PluginManagerCore.isRunningFromSources() || AppMode.isRunningFromDevBuild()) && !ApplicationManagerEx.isInIntegrationTest()) {
      throw ExtensionNotApplicableException.create()
    }

    app.messageBus.simpleConnect().subscribe(AppLifecycleListener.TOPIC, object : AppLifecycleListener {
      override fun appWillBeClosed(isRestart: Boolean) {
        appClosing = true
      }
    })

    service<UnfinishedFreezeReportService>().scheduleUnfinishedFreezesReport()
  }

  @Suppress("CompanionObjectInExtension")
  companion object {
    internal fun saveAppInfo(appInfoFile: Path, overwrite: Boolean) {
      if (overwrite || !Files.exists(appInfoFile)) {
        Files.createDirectories(appInfoFile.parent)
        Files.writeString(appInfoFile, appInfoString)
      }
    }

    internal fun analyzeFreeze(attachments: List<Attachment>): PluginId? {
      val dumps = attachments
        .filter { it.name.startsWith(DUMP_PREFIX) }

      val bestAttachment = when {
        dumps.size < MIN_DUMPS_COUNT_FOR_ANALYSIS -> null
        dumps.size == MIN_DUMPS_COUNT_FOR_ANALYSIS -> dumps[0]
        else -> dumps[dumps.size / 2]
      }

      return bestAttachment?.let { analyzeFreezeCausingPlugin(bestAttachment.displayText) }?.plugin
    }

    internal fun checkProfilerCrash(crashContent: String) {
      EP_NAME.forEachExtensionSafe { it.checkCrash(crashContent) }
    }
  }

  override suspend fun uiFreezeStarted(freeze: FreezeSession, coroutineScope: CoroutineScope) {
    val telemetry = FreezeReporterTelemetry.start()
    telemetry.freezeDetected()
    if (!DEBUG && DebugAttachDetector.isAttached()) {
      telemetry.finishNotSent(FreezeNotSentReason.DEBUGGER_ATTACHED)
      return
    }

    val maxDumpDuration = FreezeReporterRegistry.maxDumpDurationMs()
    if (maxDumpDuration <= 0) {
      telemetry.finishNotSent(FreezeNotSentReason.SAMPLING_DISABLED)
      return
    }

    evictOldestFreezes()
    freezes[freeze] = FreezeReportState(IdeaFreezeSamplingTask(freeze.reportDir, maxDumpDuration, coroutineScope), telemetry)
  }

  /** A freeze that never finishes must not keep its state forever. */
  private fun evictOldestFreezes() {
    while (freezes.size >= MAX_TRACKED_FREEZES) {
      val oldest = freezes.keys.minByOrNull { it.id } ?: return
      val state = freezes.remove(oldest) ?: continue
      LOG.warn("Dropping the report of $oldest: too many unrecorded freezes")
      state.sampler.stop()
      state.telemetry.finishNotSent(FreezeNotSentReason.INTERRUPTED_BY_NEW_FREEZE)
    }
  }

  @Suppress("BlockingMethodInNonBlockingContext")
  override suspend fun dumpedThreads(freeze: FreezeSession, toFile: Path, dump: ThreadDump) {
    val state = freezes[freeze] ?: return
    val dir = toFile.parent
    val performanceWatcher = PerformanceWatcher.getInstance()
    state.mutex.withLock {
      state.addDump(dump)
      if (state.finished) {
        // the unfinished-freeze files are only for a freeze that kills the IDE; the freeze end has deleted them
        return
      }

      val sampled = state.sampler.sampled(end = null)
      val duration = sampled.summary.coverage.inWholeMilliseconds + performanceWatcher.unresponsiveInterval
      val stalls = processStallsBetween(freeze.startedAt, SystemClock.now())
      val event = createEvent(state, sampled, stalls, duration, attachments = emptyList(), dir, performanceWatcher, finished = false) ?: return
      try {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve(MESSAGE_FILE_NAME), event.message)
        // Store only the common stacktrace as plain text (avoid unsafe Java binary (de)serialization of the throwable).
        Files.writeString(dir.resolve(THROWABLE_FILE_NAME), serializeStackTrace(event.throwable.stackTrace))
        saveAppInfo(dir.resolve(APP_INFO_FILE_NAME), false)
      }
      catch (e: IOException) {
        LOG.infoWithDebug("Error on dumping threads", e)
      }
    }
  }

  override suspend fun uiFreezeFinished(freeze: FreezeSession, durationMs: Long) {
    val state = freezes[freeze] ?: return
    state.sampler.stop()
    state.mutex.withLock {
      state.finished = true
      cleanup(freeze.reportDir)
    }
  }

  override suspend fun uiFreezeAbandoned(freeze: FreezeSession) {
    val state = freezes.remove(freeze) ?: return
    state.sampler.stop()
    state.mutex.withLock {
      state.finished = true
      cleanup(freeze.reportDir)
    }
    state.telemetry.finishNotSent(FreezeNotSentReason.ABANDONED)
  }

  override suspend fun uiFreezeRecorded(freeze: FreezeSession, durationMs: Long, reportDir: Path?) {
    val state = freezes.remove(freeze) ?: return
    val telemetry = state.telemetry

    try {
      if (!FreezeReporterRegistry.isReporterEnabled()) {
        telemetry.finishNotSent(FreezeNotSentReason.REPORTER_DISABLED, durationMs)
        return
      }

      LOG.debug("UI freeze recorded for $durationMs ms")

      if ((durationMs / 1000).toInt() <= FreezeReporterRegistry.durationThresholdSeconds() && !ApplicationManagerEx.isInIntegrationTest()) {
        LOG.debug("Ignoring freeze, below duration threshold")
        telemetry.finishNotSent(FreezeNotSentReason.BELOW_DURATION_THRESHOLD, durationMs)
        return
      }

      if (state.commonStack.isNullOrEmpty()) {
        LOG.debug("Ignoring freeze, no common stack found in dumps")
        telemetry.finishNotSent(FreezeNotSentReason.NO_COMMON_STACK, durationMs)
        return
      }

      // the sampler stops a while after the freeze end, and under load much later; those samples show a responsive EDT
      val freezeEnd = freeze.startedAt + durationMs.milliseconds
      val sampled = state.sampler.sampled(end = freezeEnd)
      val dumps = state.dumpsSnapshot()
      if (!sampled.isValid() || dumps.size < MIN_DUMPS_COUNT_FOR_ANALYSIS) {
        LOG.debug("Ignoring freeze, not enough dumps collected")
        telemetry.finishNotSent(FreezeNotSentReason.NOT_ENOUGH_DUMPS, durationMs)
        return
      }

      val attachments = ArrayList<Attachment>()
      addDumpsAttachments(from = dumps, textMapper = { it.rawDump }, container = attachments)
      if (reportDir != null) {
        EP_NAME.forEachExtensionSafe { attachments.addAll(it.getAttachments(reportDir)) }
      }

      val stalls = processStallsBetween(freeze.startedAt, freezeEnd)
      val loggingEvent = createEvent(state, sampled, stalls, durationMs, attachments, reportDir, PerformanceWatcher.getInstance(), finished = true)
      if (loggingEvent != null) {
        processDumps(dumps, loggingEvent, durationMs, telemetry)
      }
      else {
        telemetry.finishNotSent(FreezeNotSentReason.EVENT_CREATION_FAILED, durationMs)
      }
    }
    catch (e: Throwable) {
      telemetry.finishNotSent(FreezeNotSentReason.PROCESSING_FAILED, durationMs)
      throw e
    }
  }

  private suspend fun processDumps(
    dumps: ArrayList<ThreadDump>,
    loggingEvent: LogMessage,
    durationMs: Long,
    telemetry: FreezeReporterTelemetry,
  ) {
    try {
      if (dumps.isEmpty()) {
        telemetry.freezeNotSent(FreezeNotSentReason.NOT_ENOUGH_DUMPS, durationMs)
        return
      }

      LOG.debug("Reporting freeze to MessagePool")
      MessagePool.getInstance().addErrorMessage(loggingEvent) // always put freezes to MessagePool

      val reason = PluginUtil.getInstance().findPluginId(loggingEvent.throwable)
      if (reason != null) {
        LifecycleUsageTriggerCollector.pluginFreezeDetected(reason, durationMs, false)
        thisLogger().warn("Identified UI freeze in plugin ${reason} for $durationMs ms")
      }

      val isAutoReportEnabled = ExceptionAutoReportUtil.isAutoReportEnabled()
      if (isAutoReportEnabled && ExceptionAutoReportUtil.isAutoReportableException(loggingEvent)) {
        LOG.debug("UI freeze will be automatically reported, do not show to user")

        telemetry.freezeQueued(durationMs)
        return // do not show freeze notifications, reported automatically
      }

      if (isAutoReportEnabled) {
        telemetry.freezeNotSent(FreezeNotSentReason.NOT_AUTO_REPORTABLE, durationMs)
      }
      else {
        telemetry.freezeNotSent(FreezeNotSentReason.AUTO_REPORT_DISABLED, durationMs)
      }

      LOG.debug("Reporting freeze to plugin notifications")
      if (reason != null) {
        for (notifier in FREEZE_NOTIFIER_EP.extensionList) {
          try {
            notifier.notifyFreeze(loggingEvent, reason, dumps, durationMs)
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to notify freeze", e)
          }
        }
      }
    }
    catch (e: Throwable) {
      telemetry.freezeNotSent(FreezeNotSentReason.PROCESSING_FAILED, durationMs)
      throw e
    }
    finally {
      telemetry.finish()
    }
  }

  /**
   * In Diogen, we check that there is at least one method in 'report.txt' that lasts 1+ second,
   * which also exists in threadDumps in the thread responsible for a freeze.
   *
   * So the reports shorter than one second shall not be sent.
   */
  private fun createEvent(
    state: FreezeReportState,
    sampled: SampledFreeze,
    processStalls: List<ProcessStall>,
    duration: Long,
    attachments: List<Attachment>,
    reportDir: Path?,
    performanceWatcher: PerformanceWatcher,
    finished: Boolean,
  ): LogMessage? {
    if (!sampled.isValid()) return null
    val causeThreads = sampled.causeThreads
    if (causeThreads.isEmpty()) return null
    val intervalMs = sampled.intervalMs
    val jitProblem = performanceWatcher.jitProblem
    val allInEdt = causeThreads.all { ThreadDumper.isEDT(it) }
    val root = buildTree(threadInfos = causeThreads, time = intervalMs)
    val classLoadingRatio = countClassLoading(causeThreads) * 100 / causeThreads.size
    val commonStackNode = root.findDominantCommonStack((causeThreads.size * intervalMs * COMMON_SUB_STACK_WEIGHT).toLong())
    var commonStack = commonStackNode?.getStack()
    var nonEdtCause = false

    // fallback to simple EDT common
    if (commonStack.isNullOrEmpty()) {
      commonStack = state.commonStack
    }
    else {
      nonEdtCause = !ThreadDumper.isEDT(commonStackNode!!.threadInfo!!)
    }

    val reportText = root.dump()
    try {
      if (reportDir != null) {
        Files.createDirectories(reportDir)
        Files.writeString(reportDir.resolve("$REPORT_PREFIX.txt"), reportText)
      }
    }
    catch (_: IOException) { }

    if (commonStack.isNullOrEmpty() || commonStack.any { skippedFrame(it) }) {
      return null
    }

    val durationInSeconds = duration / 1000
    val edtNote = if (allInEdt) "in EDT " else ""
    var message = """Freeze ${edtNote}for $durationInSeconds seconds
${if (finished) "" else if (appClosing) "IDE is closing. " else "IDE KILLED! "}${formatSampledTime(sampled.summary, intervalMs)}"""
    if (jitProblem != null) {
      message += ", $jitProblem"
    }
    val gcTime = formatGcTime(sampled.summary)
    if (gcTime != null) {
      message += ", $gcTime, Class loading: $classLoadingRatio%"
    }
    val stallText = formatProcessStalls(processStalls)
    if (stallText != null) {
      message += ", $stallText"
    }
    if (DebugAttachDetector.isDebugEnabled()) {
      message += ", debug agent: on"
    }
    val processCpuLoad = state.sampler.processCpuLoad
    if (processCpuLoad > 0) {
      message += ", CPU load: ${(processCpuLoad * 100).toInt()}%"
    }
    if (nonEdtCause) {
      message += "\n\nThe stack is from the thread that was blocking EDT"
    }
    val report = createReportAttachment(durationInSeconds, reportText)
    val pluginId = analyzeFreeze(attachments)

    return LogMessage(Freeze(pluginId, IdeaLogger.ourLastActionId, commonStack), message, attachments + report)
  }
}

@ApiStatus.Internal
object FreezeAnalysisFacade {
  fun analyzeFreeze(dump: String): FreezeCauseResult? {
    return analyzeFreezeCausingPlugin(dump)
  }
}

private class CallTreeNode(
  private val stackTraceElement: StackTraceElement?,
  private val parent: CallTreeNode?,
  @JvmField var time: Int,
  @JvmField val threadInfo: ThreadInfo?,
) {
  private val children = SmartList<CallTreeNode>()
  private val depth: Int = if (parent == null) 0 else parent.depth + 1

  fun addCallee(e: StackTraceElement?, time: Int, threadInfo: ThreadInfo?): CallTreeNode {
    for (child in children) {
      if (compareStackTraceElements(child.stackTraceElement!!, e!!)) {
        child.time += time
        return child
      }
    }
    val child = CallTreeNode(stackTraceElement = e, parent = this, time = time, threadInfo = threadInfo)
    children.add(child)
    return child
  }

  fun getMostHitChild(): CallTreeNode? {
    var currentMax: CallTreeNode? = null
    for (child in children) {
      if (currentMax == null || child.time > currentMax.time) {
        currentMax = child
      }
    }
    return currentMax
  }

  override fun toString(): String = "$time $stackTraceElement"

  fun appendIndentedString(builder: StringBuilder) {
    repeat(depth) { builder.append(' ') }
    builder.append(stackTraceElement!!.className).append(".").append(stackTraceElement.methodName).append(" ").append(time).append(
      "ms").append('\n')
  }

  fun dump(): String {
    val stringBuilder = StringBuilder()
    val nodes = LinkedList(children)
    while (!nodes.isEmpty()) {
      val node = nodes.removeFirst()
      node.appendIndentedString(stringBuilder)
      nodes.addAll(0, node.children.sortedWith(TIME_COMPARATOR))
    }
    return stringBuilder.toString()
  }

  fun getStack(): List<StackTraceElement> {
    val result = ArrayList<StackTraceElement>()
    var node: CallTreeNode? = this
    while (true) {
      result.add((node?.stackTraceElement ?: break))
      node = node.parent
    }
    return result
  }

  fun findDominantCommonStack(threshold: Long): CallTreeNode? {
    var node: CallTreeNode? = getMostHitChild() ?: return null
    while (node != null && !node.children.isEmpty()) {
      val mostHitChild = node.getMostHitChild()
      if (mostHitChild == null || mostHitChild.time <= threshold) break
      node = mostHitChild
    }
    return node
  }
}

private val TIME_COMPARATOR: Comparator<CallTreeNode> = Comparator.comparingInt<CallTreeNode> { it.time }.reversed()

private fun buildTree(threadInfos: List<ThreadInfo>, time: Int): CallTreeNode {
  val root = CallTreeNode(null, null, 0, null)
  for (thread in threadInfos) {
    var node = root
    val stack = thread.stackTrace
    for (i in stack.indices.reversed()) {
      node = node.addCallee(stack[i], time, thread)
    }
  }
  return root
}

private val EP_NAME = ExtensionPointName<FreezeProfiler>("com.intellij.diagnostic.freezeProfiler")

/** The sampling task whose freeze runs the [FreezeProfiler] session now. */
private val profilerOwner = AtomicReference<IdeaFreezeSamplingTask?>()

private const val REPORT_PREFIX = "report"
private const val DUMP_PREFIX = "dump"
private const val MESSAGE_FILE_NAME = ".message"
private const val THROWABLE_FILE_NAME = ".throwable-stack"

private const val STACK_FRAME_FIELD_SEPARATOR = "\t"

/**
 * Serializes the freeze common stacktrace as plain text, one frame per line, so that the `.throwable-stack` report file does not rely on
 * unsafe Java binary serialization. Each frame keeps its class, method, file and line so it can be reconstructed losslessly.
 */
@ApiStatus.Internal
fun serializeStackTrace(stackTrace: Array<StackTraceElement>): String =
  stackTrace.joinToString("\n") { frame ->
    listOf(frame.className, frame.methodName, frame.fileName ?: "", frame.lineNumber.toString())
      .joinToString(STACK_FRAME_FIELD_SEPARATOR)
  }

@ApiStatus.Internal
fun deserializeStackTrace(text: String): List<StackTraceElement> =
  text.lineSequence()
    .filter { it.isNotBlank() }
    .mapNotNull { line ->
      val fields = line.split(STACK_FRAME_FIELD_SEPARATOR)
      if (fields.size < 4) return@mapNotNull null
      StackTraceElement(fields[0], fields[1], fields[2].ifEmpty { null }, fields[3].toIntOrNull() ?: -1)
    }
    .toList()

internal const val APP_INFO_FILE_NAME: String = ".appinfo"

// common stack contains more than the specified % samples
private const val COMMON_SUB_STACK_WEIGHT = 0.25
private const val MAX_SCATTERED_DUMPS_COUNT = 10
private const val MIN_DUMPS_COUNT_FOR_ANALYSIS = 2

// a freeze that started earlier and is still unrecorded is dropped when this many are tracked
private const val MAX_TRACKED_FREEZES = 4

/**
 * Set DEBUG = true to enable freeze-detection regardless of other settings.
 *
 * By default, freeze detection is off for IDE running from sources -- to filter out freezes during development and especially
 * during debugging.
 * Freeze detection could also be disabled with a sys('idea.force.freeze.reports') variable (see [.isEnabled] for details).
 * DEBUG = true overrides all this and enables freeze detection anyway
 * -- useful, e.g., while developing/debugging freeze detection code itself.
 */
private val DEBUG = "false".toBoolean()

@Service
internal class UnfinishedFreezeReportService(val coroutineScope: CoroutineScope) {
  fun scheduleUnfinishedFreezesReport() {
    if (DEBUG
        || (!PluginManagerCore.isRunningFromSources() && !AppMode.isRunningFromDevBuild())
        || ApplicationManagerEx.isInIntegrationTest()) {
      coroutineScope.launch(Dispatchers.IO) {
        reportUnfinishedFreezes()
      }
    }
  }

  private suspend fun reportUnfinishedFreezes() {
    serviceAsync<PerformanceWatcher>().processUnfinishedFreeze { dir, duration ->
      val files = try {
        withContext(Dispatchers.IO) {
          Files.newDirectoryStream(dir).use { it.toList() }
        }
      }
      catch (_: IOException) {
        return@processUnfinishedFreeze
      }

      // report deadly freeze
      if (duration > FreezeReporterRegistry.durationThresholdSeconds()) {
        logger<IdeaFreezeReporter>().info("Detected unfinished freeze ${dir.name} with duration ${duration}ms")

        try {
          LifecycleUsageTriggerCollector.onDeadlockDetected()
          if (isUnfinishedFreezeReportEnabled()) {
            reportDeadlocks(files = files, duration = duration, dir = dir)
          }
        }
        catch (e: IOException) {
          logger<IdeaFreezeReporter>().warn(e)
        }
      }
      cleanup(dir)
    }
  }

  private suspend fun reportDeadlocks(files: List<Path>, duration: Int, dir: Path) {
    val attachments = ArrayList<Attachment>()
    var message: String? = null
    var appInfo: String? = null
    var stacktraceCommonPart: List<StackTraceElement> = emptyList()
    val dumps = ArrayList<String>()

    for (file in files) {
      currentCoroutineContext().ensureActive()
      val name = file.fileName.toString()

      suspend fun readText(): String {
        return withContext(Dispatchers.IO) {
          EelFiles.readString(file)
        }
      }

      when {
        MESSAGE_FILE_NAME == name -> {
          message = readText()
        }
        THROWABLE_FILE_NAME == name -> {
          try {
            stacktraceCommonPart = deserializeStackTrace(readText())
          }
          catch (_: Exception) {
            currentCoroutineContext().ensureActive()
          }
        }
        APP_INFO_FILE_NAME == name -> {
          appInfo = readText()
        }
        name.startsWith(REPORT_PREFIX) -> {
          attachments.add(createReportAttachment(duration.toLong(), readText()))
        }
        name.startsWith(PerformanceWatcher.DUMP_PREFIX) -> {
          dumps.add(readText())
        }
      }
    }

    addDumpsAttachments(dumps, { it }, attachments)
    EP_NAME.forEachExtensionSafe { attachments.addAll(it.getAttachments(dir)) }

    var throwable: Throwable? = null
    if (stacktraceCommonPart.isNotEmpty()) {
      // reanalyze dumps
      val pluginId = IdeaFreezeReporter.analyzeFreeze(attachments)
      if (pluginId != null) {
        LOG.warn("Identified a deadlock with '$pluginId' plugin in ${dir.name}")
      }

      // Always rebuild a fresh Freeze from the stored common stacktrace text
      throwable = Freeze(pluginId, null, stacktraceCommonPart)
    }

    if (message != null && throwable != null && !attachments.isEmpty()) {
      val event = LogMessage(throwable, message, attachments)
      event.appInfo = appInfo

      LOG.info("Reporting deadlock ${dir.name} to user")
      MessagePool.getInstance().addErrorMessage(event)
    }
  }

  private suspend fun isUnfinishedFreezeReportEnabled(): Boolean {
    val app = ApplicationManager.getApplication()
    return app.isEAP || app.isInternal
           || ExceptionAutoReportUtil.isAutoReportEnabled()
           || System.getProperty("idea.force.freeze.reports").toBoolean()
  }
}

private fun createReportAttachment(durationInSeconds: Long, text: String): Attachment =
  Attachment("$REPORT_PREFIX-${durationInSeconds}s.txt", text).apply { this.isIncluded = true }

// get max-N scattered elements
private fun <T> addDumpsAttachments(from: List<T>, textMapper: (T) -> String, container: MutableList<Attachment>) {
  val size = from.size.coerceAtMost(MAX_SCATTERED_DUMPS_COUNT)
  val step = from.size / size
  for (i in 0 until size) {
    val attachment = Attachment("$DUMP_PREFIX-$i.txt", textMapper(from[i * step]))
    attachment.isIncluded = true
    container.add(attachment)
  }
}

private fun cleanup(dir: Path) {
  try {
    Files.deleteIfExists(dir.resolve(MESSAGE_FILE_NAME))
    Files.deleteIfExists(dir.resolve(THROWABLE_FILE_NAME))
    Files.deleteIfExists(dir.resolve(APP_INFO_FILE_NAME))
  }
  catch (e: IOException) {
    LOG.debug("Unable to clean up reporting dirs", e)
  }
}

private fun getCauseThread(threadInfos: Array<ThreadInfo>): ThreadInfo? { // ensure sorted for better read action matching
  ThreadDumper.sort(threadInfos)
  val edt = threadInfos.find { ThreadDumper.isEDT(it) }
  if (edt == null || edt.threadState == Thread.State.RUNNABLE) {
    return edt
  }

  val id = edt.lockOwnerId
  if (id != -1L) {
    for (info in threadInfos) {
      if (info.threadId == id) {
        return info
      }
    }
  }

  val lockName = edt.lockName
  if (lockName != null && lockName.contains("ReadMostlyRWLock")) {
    var readLockNotRunnable: ThreadInfo? = null
    for (info in threadInfos) {
      if (isWithReadLock(info)) {
        if (info.threadState == Thread.State.RUNNABLE) {
          return info
        }

        if (readLockNotRunnable == null) {
          readLockNotRunnable = info
        }
      }
    }
    if (readLockNotRunnable != null) {
      return readLockNotRunnable
    }
  }
  return edt
}

private fun isWithReadLock(thread: ThreadInfo): Boolean {
  var read = false
  for (s in thread.stackTrace) {
    val methodName = s.methodName
    if (methodName == "runReadAction" || methodName == "tryRunReadAction" || methodName == "insideReadAction") {
      read = true
    }
    if (methodName == "waitABit") {
      return false
    }
  }
  return read
}

private fun skippedFrame(e: StackTraceElement): Boolean =
  e.className == ApplicationImpl::class.java.name && e.methodName == "runEdtProgressWriteAction"

private fun countClassLoading(causeThreads: List<ThreadInfo>): Int =
  causeThreads.count { threadInfo -> threadInfo.stackTrace.any { isClassLoading(it) } }

private fun isClassLoading(stackTraceElement: StackTraceElement): Boolean =
  "loadClass" == stackTraceElement.methodName && "java.lang.ClassLoader" == stackTraceElement.className

/** The report data of one freeze. Change the dump list, the common stack, and the [finished] flag under [mutex]. */
private class FreezeReportState(@JvmField val sampler: IdeaFreezeSamplingTask, @JvmField val telemetry: FreezeReporterTelemetry) {
  @JvmField
  val mutex: Mutex = Mutex()

  private val dumps = ArrayList<ThreadDump>()

  @Volatile
  var commonStack: List<StackTraceElement>? = null
    private set

  /** Set at the freeze end. A later dump still joins the report but no longer writes the unfinished-freeze files. */
  var finished: Boolean = false

  /** Call under [mutex]. */
  fun addDump(dump: ThreadDump) {
    dumps.add(dump)
    val edtStack = dump.edtStackTrace ?: return
    val current = commonStack
    @Suppress("ReplaceJavaStaticMethodWithKotlinAnalog")
    commonStack = if (current == null) java.util.List.of(*edtStack) else getStacktraceCommonPart(current, edtStack)
  }

  suspend fun dumpsSnapshot(): ArrayList<ThreadDump> = mutex.withLock { ArrayList(dumps) }
}

private class IdeaFreezeSamplingTask(val reportDir: Path, maxDurationMs: Int, coroutineScope: CoroutineScope) :
  SamplingTask(dumpInterval = 100, maxDurationMs = maxDurationMs, coroutineScope = coroutineScope) {

  private class Sample(@JvmField val point: SamplePoint, @JvmField val causeThread: ThreadInfo?)

  private val samples = ArrayList<Sample>()

  private val stopLock = Any()
  private var stopped = false

  init {
    fireStartEvent()
    job.start()
  }

  override suspend fun processDumpedThreads(infos: Array<ThreadInfo>, sample: SamplePoint) {
    val causeThread = getCauseThread(infos)
    synchronized(samples) {
      samples.add(Sample(sample, causeThread))
    }
  }

  /**
   * The samples taken until [end], or all samples when [end] is `null`.
   * The sampling coroutine appends while a dump or the freeze end reads.
   */
  fun sampled(end: ComparableTimeMark?): SampledFreeze {
    val kept = synchronized(samples) {
      if (end == null) samples.toList() else samples.filter { it.point.at <= end }
    }
    return SampledFreeze(kept.mapNotNull { it.causeThread }, SamplingSummary.of(start, kept.map { it.point }), dumpInterval)
  }

  override fun stop() {
    super.stop()
    fireStopEvent()
  }

  override suspend fun stopAndWait() {
    super.stopAndWait()
    fireStopEvent()
  }

  override fun samplingFinished() {
    fireStopEvent()
  }

  /** Overlapping freezes share the profilers, so only the first freeze of an overlap gets a profiler session. */
  private fun fireStartEvent() {
    if (profilerOwner.compareAndSet(null, this)) {
      EP_NAME.forEachExtensionSafe { it.start(reportDir) }
    }
  }

  /** Stops the profilers once. A second call waits until the first one ends, because the report reads the files of the profilers. */
  private fun fireStopEvent() {
    synchronized(stopLock) {
      if (!stopped) {
        stopped = true
        if (profilerOwner.get() === this) {
          try {
            EP_NAME.forEachExtensionSafe { it.stop(reportDir) }
          }
          finally {
            profilerOwner.set(null)
          }
        }
      }
    }
  }
}

private fun processStallsBetween(from: ComparableTimeMark, to: ComparableTimeMark): List<ProcessStall> {
  return (PerformanceWatcher.getInstance() as? PerformanceWatcherImpl)?.processStallsBetween(from, to) ?: emptyList()
}

private class SampledFreeze(@JvmField val causeThreads: List<ThreadInfo>, @JvmField val summary: SamplingSummary, @JvmField val intervalMs: Int) {
  fun isValid(): Boolean = summary.sampleCount > (1000 / intervalMs)
}

@ApiStatus.Internal
object FreezeReporterRegistry {
  const val ENABLED: String = "freeze.reporter.enabled"
  const val MAX_DUMP_DURATION_MS: String = "freeze.reporter.maxDumpDuration.ms"
  const val DURATION_THRESHOLD_SECONDS: String = "freeze.reporter.duration.threshold.seconds"

  private const val DEFAULT_MAX_DUMP_DURATION_MS = 40_000
  private const val DEFAULT_DURATION_THRESHOLD_SECONDS = 10

  @Volatile
  private var overrides = FreezeReporterOverrides()

  fun setOverrides(
    enabled: Boolean?,
    maxDumpDurationMs: Int?,
    durationThresholdSeconds: Int?,
  ) {
    overrides = FreezeReporterOverrides(enabled, maxDumpDurationMs, durationThresholdSeconds)
  }

  fun isReporterEnabled(): Boolean = overrides.enabled ?: Registry.`is`(ENABLED, false)

  fun maxDumpDurationMs(): Int {
    return overrides.maxDumpDurationMs ?: Registry.intValue(MAX_DUMP_DURATION_MS, DEFAULT_MAX_DUMP_DURATION_MS)
  }

  fun durationThresholdSeconds(): Int {
    val threshold = overrides.durationThresholdSeconds ?: Registry.intValue(
      DURATION_THRESHOLD_SECONDS,
      DEFAULT_DURATION_THRESHOLD_SECONDS,
    )
    return threshold.coerceAtLeast(0)
  }
}

private data class FreezeReporterOverrides(
  val enabled: Boolean? = null,
  val maxDumpDurationMs: Int? = null,
  val durationThresholdSeconds: Int? = null,
)
