package com.intellij.terminal.frontend.fus

import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.frontend.view.impl.TerminalCursorPainterListener
import org.jetbrains.plugins.terminal.fus.ReworkedTerminalUsageCollector
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.fus.TerminalTabOpeningWay
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Reports the startup latencies of one terminal view to FUS: the start of the shell, the first paint of the cursor and the
 * first output. It reports each event once, so the cursor painters and the output models of both editors share one instance.
 * The latencies start at [TerminalStartupFusInfo.startTimeMillis].
 */
internal class TerminalStartupTracker(
  private val startupFusInfo: TerminalStartupFusInfo,
) : TerminalCursorPainterListener, TerminalOutputModelListener {
  // FUS does not track the latency of a restored tab.
  private val isReportedToFus: Boolean = startupFusInfo.way != TerminalTabOpeningWay.TABS_RESTORE

  /** Guarded by EDT */
  private var cursorPaintedReported = false

  /** Guarded by EDT */
  private var firstOutputReported = false

  /** Call it once, when the input channel of the shell is ready. */
  fun shellStarted() {
    if (!isReportedToFus) return
    val latency = latencyFromStart()
    ReworkedTerminalUsageCollector.logStartupShellStartingLatency(startupFusInfo.way, latency)
    LOG.info("Reworked terminal startup shell starting latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun cursorPainted() {
    if (!isReportedToFus || cursorPaintedReported) return
    cursorPaintedReported = true
    val latency = latencyFromStart()
    ReworkedTerminalUsageCollector.logStartupCursorShowingLatency(startupFusInfo.way, latency)
    LOG.info("Reworked terminal startup cursor showing latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun afterContentChanged(event: TerminalContentChangeEvent) {
    if (!isReportedToFus || firstOutputReported || !hasAnyMeaningfulText(event.model)) return
    firstOutputReported = true
    val latency = latencyFromStart()
    ReworkedTerminalUsageCollector.logStartupFirstOutputLatency(startupFusInfo.way, latency)
    LOG.info("Reworked terminal startup first output latency: ${latency.inWholeMilliseconds} ms")
  }

  private fun hasAnyMeaningfulText(model: TerminalOutputModel): Boolean {
    // Do not consider the '%' character as meaningful because Zsh can print and remove it several times on startup.
    return model.getText(model.startOffset, model.endOffset).any { !it.isWhitespace() && it != '%' }
  }

  private fun latencyFromStart(): Duration = (System.currentTimeMillis() - startupFusInfo.startTimeMillis).milliseconds

  private companion object {
    val LOG = logger<TerminalStartupTracker>()
  }
}
