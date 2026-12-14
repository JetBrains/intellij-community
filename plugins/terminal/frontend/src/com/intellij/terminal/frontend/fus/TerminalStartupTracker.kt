package com.intellij.terminal.frontend.fus

// @spec community/plugins/terminal/openspec/specs/startup-metrics/spec.md

import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.frontend.view.impl.TerminalCursorPainterListener
import org.jetbrains.plugins.terminal.fus.ReworkedTerminalUsageCollector
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.fus.TerminalTabOpeningWay
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Tracks the startup of one terminal view: the start of the shell, the first paint of the cursor, the first output and the
 * ready prompt. It reports each event once, so the cursor painters and the output models of both editors share one instance.
 * The times start at [TerminalStartupFusInfo.startTimeMillis].
 *
 * It reports the first three events to FUS. At the first output and at the ready prompt, it gives the events to
 * [TerminalStartupLatencyRecorder].
 */
internal class TerminalStartupTracker(
  private val startupFusInfo: TerminalStartupFusInfo,
) : TerminalCursorPainterListener, TerminalOutputModelListener {
  // FUS does not track the latency of a restored tab.
  private val isReportedToFus: Boolean = startupFusInfo.way != TerminalTabOpeningWay.TABS_RESTORE

  private val lock = ReentrantLock()

  /** Guarded by [lock] */
  private var processStartedMillis: Long? = null

  /** Guarded by [lock] */
  private var cursorPaintedMillis: Long? = null

  /** Guarded by [lock] */
  private var firstOutputMillis: Long? = null

  /** Call it once, when the input channel of the shell is ready. */
  fun shellStarted() {
    val now = System.currentTimeMillis()
    lock.withLock { processStartedMillis = now }
    if (!isReportedToFus) return
    val latency = latencyFromStart(now)
    ReworkedTerminalUsageCollector.logStartupShellStartingLatency(startupFusInfo.way, latency)
    LOG.info("Reworked terminal startup shell starting latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun cursorPainted() {
    val now = lock.withLock {
      if (cursorPaintedMillis != null) return
      System.currentTimeMillis().also { cursorPaintedMillis = it }
    }
    if (!isReportedToFus) return
    val latency = latencyFromStart(now)
    ReworkedTerminalUsageCollector.logStartupCursorShowingLatency(startupFusInfo.way, latency)
    LOG.info("Reworked terminal startup cursor showing latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun afterContentChanged(event: TerminalContentChangeEvent) {
    val times = lock.withLock {
      if (firstOutputMillis != null || !hasAnyMeaningfulText(event.model)) return
      val now = System.currentTimeMillis()
      firstOutputMillis = now
      TerminalStartupTimes(
        way = startupFusInfo.way,
        startMillis = startupFusInfo.startTimeMillis,
        processStartedMillis = processStartedMillis,
        cursorPaintedMillis = cursorPaintedMillis,
        firstOutputMillis = now,
      )
    }
    if (isReportedToFus) {
      val latency = latencyFromStart(times.firstOutputMillis)
      ReworkedTerminalUsageCollector.logStartupFirstOutputLatency(startupFusInfo.way, latency)
      LOG.info("Reworked terminal startup first output latency: ${latency.inWholeMilliseconds} ms")
    }
    TerminalStartupLatencyRecorder.getInstance().recordStartup(times)
  }

  /** Call it once, when the shell integration reports the first prompt. */
  fun promptReady() {
    TerminalStartupLatencyRecorder.getInstance()
      .recordPromptReady(startupFusInfo.way, startupFusInfo.startTimeMillis, System.currentTimeMillis())
  }

  private fun hasAnyMeaningfulText(model: TerminalOutputModel): Boolean {
    // Do not consider the '%' character as meaningful because Zsh can print and remove it several times on startup.
    return model.getText(model.startOffset, model.endOffset).any { !it.isWhitespace() && it != '%' }
  }

  private fun latencyFromStart(eventMillis: Long): Duration = (eventMillis - startupFusInfo.startTimeMillis).milliseconds

  private companion object {
    val LOG = logger<TerminalStartupTracker>()
  }
}
