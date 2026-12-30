// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.caret

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorSettings
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.caret.model.CaretSettings
import com.intellij.openapi.editor.impl.caret.model.CaretCursor
import com.intellij.openapi.editor.impl.caret.model.CaretEasing
import com.intellij.openapi.editor.impl.caret.model.CaretFrameInterval
import com.intellij.openapi.editor.impl.caret.model.CaretPlacement
import com.intellij.openapi.editor.impl.caret.model.CaretRepaintMetrics
import com.intellij.openapi.editor.impl.caret.model.CaretTick
import com.intellij.openapi.editor.impl.view.animation.AnimationClock
import com.intellij.openapi.editor.impl.view.animation.AnimationTimeMark
import com.intellij.openapi.editor.registry.EditorRegistry
import com.intellij.ui.DrawUtil.isSimplifiedUI
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

//   caretMoved() |> state.updateAndGet { retarget } |> ensureLoop()
//                                                        v
//         loop() |> advanceStep(prefetching = true) |> current.advance(tick) |> propagateStep()
//           ^                                                                    |> editor.prefetchCaretFrames()
//           |                                                                    |> editor.view.repaintCarets()
//           +--- wait for nextDelay, or for a state change, while !step.isIdle
//
//   A settled move has no motion left. It skips the loop:
//   caretMoved() |> state.updateAndGet { retarget } |> advanceNow(tick) |> advanceStep(prefetching = false)
//                                                                       |> propagateStep() |> repaintCarets()
@OptIn(ExperimentalCoroutinesApi::class)
internal class EditorCaretMutator internal constructor(
  private val editor: EditorImpl,
) : Disposable {
  private val coroutineScope: CoroutineScope = editor.coroutineScope
  private val state = MutableStateFlow(CaretAnimationState.initial())
  private val settings = AtomicReference(editor.caretAnimationSettings())
  private val updateCursor = AtomicBoolean(false)
  private val mouseIsInDrag = AtomicBoolean(false)
  private val gainedFocus = AtomicBoolean(false)
  private val disposed = AtomicBoolean(false)

  init {
    editor.document.addDocumentListener(BulkUpdateListener(), this)
  }

  /**
   * Adopts the settings and the caret measurements of the editor. The view has to reinit its own settings first,
   * because it measures the caret from a font cache that only its own reinit drops.
   */
  @RequiresEdt
  fun reinitSettings() {
    settings.set(editor.caretAnimationSettings())
    val repaintMetrics = editor.view.caretRepaintMetrics
    state.update {
      it.restartBlink().withRepaintMetrics(repaintMetrics)
    }
    ensureLoop()
  }

  fun setEnabled(enabled: Boolean): Boolean {
    val previous: CaretCursor = state.getAndUpdate {
      it.withEnabled(enabled)
    }.caretCursor()
    if (previous.isEnabled() != enabled) {
      repaint(previous)
    }
    return previous.isEnabled()
  }

  fun setVisible(visible: Boolean): Boolean {
    if (visible) {
      gainedFocus.set(true)
    }
    val previousState = state.getAndUpdate {
      it.withShown(visible, AnimationClock.now())
    }
    val previous = previousState.caretCursor()
    val visibilityChanged = previous.isShown() != visible
    val becomesFullyOpaque = visible && !previous.isFullyOpaque()
    if (visibilityChanged || becomesFullyOpaque) {
      repaint(previous)
    }
    ensureLoop()
    return previous.isShown()
  }

  fun setBlinking(blinking: Boolean) {
    state.updateAndGet {
      if (blinking) {
        it.startBlink()
      } else {
        it.stopBlink()
      }
    }
    ensureLoop()
  }

  fun setMouseIsInDrag(value: Boolean) {
    mouseIsInDrag.set(value)
  }

  fun updateCaretCursor(): CaretCursor {
    updateCursor.set(true)
    var repaintNeeded = false
    val newState = state.updateAndGet {
      if (it.caretCursor().isShown()) {
        // marks the caret as active now, which holds the blink off for one quiet period
        it.withActivityAt(AnimationClock.now())
      } else {
        // shows the caret at full opacity, without restarting the quiet period
        repaintNeeded = true
        it.showFullyOpaque()
      }
    }
    if (repaintNeeded) {
      repaint(newState.caretCursor())
    }
    if (newState.isBlinkResting()) {
      // Activity that does not move the caret, such as a forward delete, has to wake the blink as well.
      ensureLoop()
    }
    return newState.caretCursor()
  }

  fun caretCursor(): CaretCursor {
    return state.value.caretCursor()
  }

  override fun dispose() {
    disposed.set(true)
    state.update {
      it.withRunning(false)
    }
  }

  @RequiresEdt
  fun caretMoved() {
    if (!editor.isPurePaintingMode && updateCursor.getAndSet(false)) {
      val placements = editor.caretPlacements()
      val repaintMetrics = editor.view.caretRepaintMetrics
      if (shouldSetCursorPositionImmediately() || isShortMove(placements)) {
        caretMovedImmediately(placements, repaintMetrics)
      } else {
        caretMovedAnimated(placements, repaintMetrics)
      }
    }
  }

  private fun caretMovedAnimated(placements: List<CaretPlacement>, repaintMetrics: CaretRepaintMetrics) {
    val caretCursor = caretCursor()
    val isCaretShown = caretCursor.wantsToBeShown() && editor.isCaretShown
    val tick = tick(CaretFrameInterval.MOVEMENT)
    val next = state.updateAndGet {
      it.retarget(placements, tick, isCaretShown, repaintMetrics)
    }
    if (next.isMotionSettled()) {
      advanceNow(tick)
    } else {
      ensureLoop()
    }
  }

  private fun caretMovedImmediately(placements: List<CaretPlacement>, repaintMetrics: CaretRepaintMetrics) {
    val tick = tick(CaretFrameInterval.MOVEMENT)
    state.update {
      it.snapTo(placements, tick, repaintMetrics)
    }
    advanceNow(tick)
  }

  /**
   * Produces one step on the calling thread, so that a settled move appears without waiting for the loop.
   */
  @RequiresEdt
  private fun advanceNow(tick: CaretTick) {
    val step = advanceStep(prefetching = false, stopWhenIdle = false) {
      tick
    }
    if (!step.isIdle) {
      ensureLoop()
    }
  }

  private fun ensureLoop() {
    if (disposed.get()) {
      return
    }
    val wasRunning = state.getAndUpdate {
      it.withRunning(true)
    }.isRunning()
    if (wasRunning) {
      return
    }
    coroutineScope.launch(DISPATCHER) {
      runCatching {
        loop()
      }.getOrHandleException {
        LOG.error("Caret animation failed", it)
      }
    }
  }

  private suspend fun loop() {
    var isRunning = true
    try {
      coroutineScope {
        val versions = Channel<Long>(Channel.CONFLATED)
        val forwarder = launch {
          state.collect { versions.trySend(it.version()) }
        }
        try {
          while (currentCoroutineContext().isActive) {
            val step = advanceStep(prefetching = true, stopWhenIdle = true) {
              loopTick()
            }
            isRunning = !step.isIdle
            if (!isRunning) {
              break
            }
            awaitFrame(versions, step)
          }
        }
        finally {
          forwarder.cancel()
        }
      }
    }
    finally {
      if (isRunning) {
        state.update {
          it.withRunning(false)
        }
      }
    }
  }

  /**
   * Wakes up when the next frame is due, or as soon as somebody else changes the state. A select, because a timeout
   * that elapses once per frame has to resume without an exception.
   */
  private suspend fun awaitFrame(versions: ReceiveChannel<Long>, step: CaretStep) {
    val start = TimeSource.Monotonic.markNow()
    var remaining = step.nextDelay
    while (remaining > Duration.ZERO) {
      val changed = select {
        versions.onReceive { it != step.version }
        onTimeout(remaining) { false }
      }
      if (changed) {
        return
      }
      remaining = step.nextDelay - start.elapsedNow()
    }
  }

  /**
   * Advances the state by one step and publishes the result. Retries until its own write wins, so that a concurrent
   * editor request is never lost.
   */
  private inline fun advanceStep(
    prefetching: Boolean,
    stopWhenIdle: Boolean,
    computeTick: CaretAnimationState.() -> CaretTick,
  ): CaretStep {
    while (true) {
      val current = state.value
      val tick = current.computeTick()
      val isFrozen = disposed.get() || editor.document.isInBulkUpdate
      val (advanced: CaretAnimationState, step: CaretStep) = if (isFrozen) {
        current.freeze(tick.now())
      } else {
        current.advance(tick, prefetching)
      }
      val shouldStopLoop = stopWhenIdle && step.isIdle
      val next: CaretAnimationState = if (shouldStopLoop) {
        advanced.withRunning(false)
      } else {
        advanced
      }
      if (state.compareAndSet(current, next)) {
        propagateStep(current, next, step)
        return step
      }
    }
  }

  private fun propagateStep(
    previousState: CaretAnimationState,
    nextState: CaretAnimationState,
    step: CaretStep,
  ) {
    if (disposed.get()) {
      return
    }
    // Erasing the previous locations also erases the carets that were removed, because the caretCursor still holds them.
    if (step.moved) {
      repaint(previousState.caretCursor())
    }
    val needsRedraw = step.moved || step.opacityChanged
    if (needsRedraw) {
      repaint(nextState.caretCursor())
    }
    // Both repaints only queue a dirty region, and the prefetch reaches the EDT through a background collector, so it
    // lands after them wherever it sits here. It goes last so that a failure to prefetch cannot erase the caret and
    // then skip the redraw that would bring it back.
    val prefetch = step.prefetch
    if (prefetch != null) {
      editor.prefetchCaretFrames(
        prefetch,
        nextState.repaintMetrics(),
        step.moved
      )
    }
  }

  private fun repaint(caretCursor: CaretCursor) {
    editor.repaintCarets(caretCursor)
  }

  /**
   * The tick of a loop frame, whose duration is however long the previous frame actually took.
   */
  private fun CaretAnimationState.loopTick(): CaretTick {
    val now = AnimationClock.now()
    return tick(frameDurationAt(now), now)
  }

  private fun tick(
    frameDuration: Duration,
    now: AnimationTimeMark = AnimationClock.now(),
  ): CaretTick {
    return CaretTick(
      now = now,
      frameDuration = frameDuration,
      settings = settings.get(),
      elapsedQuietTime = caretCursor().quietTimeAt(now),
    )
  }

  /**
   * Whether every caret stays on its visual line and moves at most [EditorRegistry.smoothCaretSnapColumns] columns,
   * which is what typing produces. Such a move snaps, because the typed character already repaints that line.
   */
  private fun isShortMove(placements: List<CaretPlacement>): Boolean {
    val maxColumns = EditorRegistry.current().smoothCaretSnapColumns()
    if (maxColumns <= 0) {
      return false
    }
    val locations = caretCursor().locations()
    if (locations.size != placements.size) {
      return false
    }
    val maxDistance = maxColumns * editor.view.plainSpaceWidth
    return placements.indices.all { i ->
      val location = locations[i]
      val placement = placements[i]
      location.caret == placement.caret() &&
      location.targetY == placement.y() &&
      abs(location.targetX - placement.x()) <= maxDistance
    }
  }

  private fun shouldSetCursorPositionImmediately(): Boolean {
    return gainedFocus.getAndSet(false) ||
           mouseIsInDrag.get() ||
           !editor.settings.isSmoothCaretMovement() ||
           shouldDisableAnimations()
  }

  private fun EditorImpl.caretAnimationSettings(): CaretSettings {
    val configuredBlinkPeriod = settings.caretBlinkPeriod.milliseconds
    val blinkPeriod = configuredBlinkPeriod.coerceAtLeast(MIN_BLINK_PERIOD)
    val blinksSmoothly = !shouldDisableAnimations() && settings.isSmoothCaretBlinking
    val registry = EditorRegistry.current()
    val configuredMoveDuration = registry.smoothCaretDurationMs()
    val moveDurationMs = configuredMoveDuration.coerceAtLeast(1)
    return CaretSettings(
      blinkPeriod = blinkPeriod,
      isBlinking = settings.isBlinkCaret,
      blinksSmoothly = blinksSmoothly,
      easing = caretEasing(),
      moveDuration = moveDurationMs.milliseconds,
      blinkTimeout = blinkTimeoutOf(registry.caretBlinkTimeoutMs()),
    )
  }

  private fun blinkTimeoutOf(timeoutMs: Int): Duration {
    return if (timeoutMs > 0) timeoutMs.milliseconds else Duration.INFINITE
  }

  private fun EditorImpl.caretEasing(): CaretEasing {
    return when (settings.caretEasing) {
      EditorSettings.CaretEasing.SNAPPY, null -> CaretEasing.SNAPPY
      EditorSettings.CaretEasing.GLIDING -> CaretEasing.GLIDING
    }
  }

  private fun shouldDisableAnimations(): Boolean {
    return isSimplifiedUI()
  }

  /**
   * Measures where every caret has to be painted right now.
   */
  private fun EditorImpl.caretPlacements(): List<CaretPlacement> {
    return caretModel.allCarets.map { caret -> caretPlacement(caret) }
  }

  private fun EditorImpl.caretPlacement(caret: Caret): CaretPlacement {
    val isRtl = caret.isAtRtlLocation
    val visualPosition = caret.visualPosition
    val origin = visualPositionToPoint2D(visualPosition.leanRight(!isRtl))
    val isAtBoundary = !isRtl && inlayModel.hasInlineElementAt(visualPosition)
    val [_, headroom, footroom] = view.lineRooms.room(visualPosition.line)
    return CaretPlacement(
      caret = caret,
      x = origin.x,
      y = origin.y,
      logicalPosition = caret.logicalPosition,
      visualColumnAdjustment = visualColumnAdjustment(caret),
      isAtBoundary = isAtBoundary,
      width = caretWidth(visualPosition, origin.x, isRtl, isAtBoundary),
      isRtl = isRtl,
      headroom = headroom,
      footroom = footroom,
    )
  }

  /**
   * How wide the caret is: the distance to the neighbouring column, capped at one space where an inline inlay makes
   * that distance arbitrarily wide.
   */
  private fun EditorImpl.caretWidth(
    visualPosition: VisualPosition,
    originX: Double,
    isRtl: Boolean,
    isAtBoundary: Boolean,
  ): Float {
    val neighbour = visualPositionToPoint2D(visualPosition.nextColumn(isRtl))
    val spanWidth = abs(neighbour.x - originX).toFloat()
    if (!isAtBoundary) {
      return spanWidth
    }
    val oneSpaceWidth = ceil(view.plainSpaceWidth.toDouble()).toFloat()
    return min(spanWidth, oneSpaceWidth)
  }

  /**
   * The column the caret spans towards, which is the previous one in right-to-left text.
   */
  private fun VisualPosition.nextColumn(isRtl: Boolean): VisualPosition {
    val step = if (isRtl) -1 else 1
    val neighbourColumn = max(0, column + step)
    return VisualPosition(line, neighbourColumn, isRtl)
  }

  /**
   * How far the caret sits from the start of the visual line its logical position maps to.
   */
  private fun visualColumnAdjustment(caret: Caret): Int {
    val visualPosition = caret.visualPosition
    val anchor = caret.editor.logicalToVisualPosition(caret.logicalPosition)
    val onAnchorLine = anchor.line == visualPosition.line
    val afterAnchor = visualPosition.column > anchor.column
    return if (onAnchorLine && afterAnchor) {
      visualPosition.column - anchor.column
    } else {
      0
    }
  }

  private inner class BulkUpdateListener : DocumentListener {
    override fun bulkUpdateStarting(document: Document) {
      val tick = tick(CaretFrameInterval.MOVEMENT)
      state.update {
        it.settle(tick)
      }
      advanceNow(tick)
    }
  }

  companion object {
    private val LOG = logger<EditorCaretMutator>()
    private val DISPATCHER: CoroutineContext = Dispatchers.Default.limitedParallelism(1, "EditorCaretMutator")

    /**
     * A blink faster than this is a strobe rather than a caret, so the configured period is floored here.
     */
    private val MIN_BLINK_PERIOD = 10.milliseconds
  }
}
