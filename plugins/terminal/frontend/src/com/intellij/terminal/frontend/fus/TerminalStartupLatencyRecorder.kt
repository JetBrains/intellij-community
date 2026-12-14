package com.intellij.terminal.frontend.fus

// @spec community/plugins/terminal/openspec/specs/startup-metrics/spec.md

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.terminal.fus.TerminalTabOpeningWay
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Emits the startup spans of each terminal view. The performance tests read them from `opentelemetry.json`.
 *
 * - [STARTUP_SPAN_NAME] ends at the first output. It does not need the shell integration.
 *   Its attributes are the milliseconds from the start to the other startup events.
 * - [PROMPT_READY_SPAN_NAME] ends at the ready prompt. Only a shell with the shell integration reports the prompt.
 *
 * Both spans start at [TerminalStartupTimes.startMillis]. The string attribute `way` is the [TerminalTabOpeningWay].
 */
@ApiStatus.Internal
@Service(Service.Level.APP)
class TerminalStartupLatencyRecorder {
  companion object {
    const val STARTUP_SPAN_NAME: String = "terminal_startup"
    const val PROMPT_READY_SPAN_NAME: String = "terminal_prompt_ready"
    private val TRACER = TelemetryManager.getInstance().getTracer(Scope("terminal", null))
    private val LOG = logger<TerminalStartupLatencyRecorder>()

    fun getInstance(): TerminalStartupLatencyRecorder = service()
  }

  private val startupCount = AtomicInteger()
  private val promptReadyCount = AtomicInteger()

  internal fun recordStartup(times: TerminalStartupTimes) {
    val builder = TRACER.spanBuilder(STARTUP_SPAN_NAME)
      .setStartTimestamp(times.startMillis, TimeUnit.MILLISECONDS)
      .setAttribute("way", times.way.name)
    times.cursorPaintedMillis?.let { builder.setAttribute("cursor_painted", it - times.startMillis) }
    times.processStartedMillis?.let { builder.setAttribute("process_started", it - times.startMillis) }
    builder.startSpan().end(times.firstOutputMillis, TimeUnit.MILLISECONDS)
    startupCount.incrementAndGet()
    LOG.info("Terminal startup of ${times.way}: the first output is in ${times.firstOutputMillis - times.startMillis} ms")
  }

  internal fun recordPromptReady(way: TerminalTabOpeningWay, startMillis: Long, promptReadyMillis: Long) {
    TRACER.spanBuilder(PROMPT_READY_SPAN_NAME)
      .setStartTimestamp(startMillis, TimeUnit.MILLISECONDS)
      .setAttribute("way", way.name)
      .startSpan()
      .end(promptReadyMillis, TimeUnit.MILLISECONDS)
    promptReadyCount.incrementAndGet()
    LOG.info("Terminal startup of $way: the prompt is ready in ${promptReadyMillis - startMillis} ms")
  }

  /** The count of the spans [STARTUP_SPAN_NAME]. A test waits for it to know that a terminal view printed its first output. */
  @VisibleForTesting
  fun getStartupCount(): Int = startupCount.get()

  /** The count of the spans [PROMPT_READY_SPAN_NAME]. */
  @VisibleForTesting
  fun getPromptReadyCount(): Int = promptReadyCount.get()
}

/** The epoch milliseconds of the startup events of one terminal view up to the first output. An event that did not happen is `null`. */
internal data class TerminalStartupTimes(
  val way: TerminalTabOpeningWay,
  val startMillis: Long,
  val processStartedMillis: Long?,
  val cursorPaintedMillis: Long?,
  val firstOutputMillis: Long,
)
