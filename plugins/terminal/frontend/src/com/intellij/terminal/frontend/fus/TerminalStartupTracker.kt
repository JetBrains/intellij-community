package com.intellij.terminal.frontend.fus

import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.frontend.view.impl.TerminalCursorPainterListener
import org.jetbrains.plugins.terminal.fus.ReworkedTerminalUsageCollector
import org.jetbrains.plugins.terminal.fus.TerminalTabOpeningWay
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import kotlin.time.TimeMark

/**
 * Reports the startup latencies of one terminal view to FUS: the start of the shell, the first paint of the cursor and the
 * first output. It reports each event once, so the cursor painters and the output models of both editors share one instance.
 */
internal class TerminalStartupTracker(
  private val triggerTime: TimeMark,
  private val openingWay: TerminalTabOpeningWay,
) : TerminalCursorPainterListener, TerminalOutputModelListener {
  /** Guarded by EDT */
  private var cursorPaintedReported = false

  /** Guarded by EDT */
  private var firstOutputReported = false

  /** Call it once, when the input channel of the shell is ready. */
  fun shellStarted() {
    val latency = triggerTime.elapsedNow()
    ReworkedTerminalUsageCollector.logStartupShellStartingLatency(openingWay, latency)
    LOG.info("Reworked terminal startup shell starting latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun cursorPainted() {
    if (cursorPaintedReported) return
    cursorPaintedReported = true
    val latency = triggerTime.elapsedNow()
    ReworkedTerminalUsageCollector.logStartupCursorShowingLatency(openingWay, latency)
    LOG.info("Reworked terminal startup cursor showing latency: ${latency.inWholeMilliseconds} ms")
  }

  override fun afterContentChanged(event: TerminalContentChangeEvent) {
    if (firstOutputReported || !hasAnyMeaningfulText(event.model)) return
    firstOutputReported = true
    val latency = triggerTime.elapsedNow()
    ReworkedTerminalUsageCollector.logStartupFirstOutputLatency(openingWay, latency)
    LOG.info("Reworked terminal startup first output latency: ${latency.inWholeMilliseconds} ms")
  }

  private fun hasAnyMeaningfulText(model: TerminalOutputModel): Boolean {
    // Do not consider the '%' character as meaningful because Zsh can print and remove it several times on startup.
    return model.getText(model.startOffset, model.endOffset).any { !it.isWhitespace() && it != '%' }
  }

  private companion object {
    val LOG = logger<TerminalStartupTracker>()
  }
}
