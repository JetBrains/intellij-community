// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.minimap.hover

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@ApiStatus.Internal
class MinimapHoverStateMachine(
  parentScope: CoroutineScope,
  private val timerContext: CoroutineContext = Dispatchers.EDT + ModalityState.nonModal().asContextElement(), // runs the delays
  private val timeSource: TimeSource = TimeSource.Monotonic,
  private val onStateChanged: (MinimapHoverTarget?) -> Unit,
): Disposable {
  private val scope = parentScope.childScope("MinimapHoverStateMachine")
  private var activeTarget: MinimapHoverTarget? = null
  private var pendingTarget: MinimapHoverTarget? = null
  private var pendingActivationJob: Job? = null
  private var pendingDeactivationJob: Job? = null
  private var lastDeactivation: TimeMark? = null

  override fun dispose() {
    cancelPendingActivation()
    cancelPendingDeactivation()
    scope.cancel()
  }

  fun activeTarget(): MinimapHoverTarget? = activeTarget

  fun pendingTarget(): MinimapHoverTarget? = pendingTarget

  /**
   * Activates [target] [INITIAL_HOVER_DELAY] after the first call with its entry.
   * A later call with the same entry replaces the pending target and keeps the delay.
   * When a target is active, activates [target] at once, or after [LEAVE_DELAY] when [target] encloses the active target.
   * Less than [RESHOW_WINDOW] after the last deactivation, activates [target] at once.
   * A null [target] deactivates the active target at once.
   */
  fun updateTarget(target: MinimapHoverTarget?) {
    cancelPendingDeactivation()
    if (target == null) {
      cancelPendingActivation()
      deactivateNow()
      return
    }

    if (target.sameAs(activeTarget)) {
      cancelPendingActivation()
      return
    }
    val pending = pendingTarget
    if (pending != null && pending.entry.isSameEntry(target.entry)) {
      pendingTarget = target
      return
    }

    cancelPendingActivation()
    val active = activeTarget
    if (active == null && !isInReshowWindow()) {
      scheduleActivation(target, INITIAL_HOVER_DELAY)
    } else if (active != null && encloses(target, active)) {
      scheduleActivation(target, LEAVE_DELAY)
    } else {
      activate(target)
    }
  }

  /**
   * Deactivates the active target [LEAVE_DELAY] after the first call.
   * A call of [updateTarget] before that cancels the deactivation.
   * Cancels a pending activation at once.
   */
  fun leaveTarget() {
    cancelPendingActivation()
    if (activeTarget == null || pendingDeactivationJob != null) return

    pendingDeactivationJob = scope.launch(timerContext) {
      delay(LEAVE_DELAY)
      pendingDeactivationJob = null
      deactivateNow()
    }
  }

  /**
   * Deactivates the active target at once and cancels the pending changes.
   * The next target waits the full [INITIAL_HOVER_DELAY].
   */
  fun reset() {
    cancelPendingActivation()
    cancelPendingDeactivation()
    deactivateNow()
    lastDeactivation = null
  }

  fun cancelPendingActivation() {
    pendingActivationJob?.cancel()
    pendingActivationJob = null
    pendingTarget = null
  }

  /**
   * Replaces the active target with [target] at once.
   * Cancels a pending activation and keeps a pending deactivation.
   */
  fun syncActiveTarget(target: MinimapHoverTarget?) {
    cancelPendingActivation()
    val current = activeTarget
    if (current == null && target == null) return
    if (current != null && target != null && current.sameAs(target)) return

    activeTarget = target
    onStateChanged(target)
  }

  private fun scheduleActivation(target: MinimapHoverTarget, activationDelay: Duration) {
    pendingTarget = target
    pendingActivationJob = scope.launch(timerContext) {
      delay(activationDelay)
      val latest = pendingTarget
      if (latest != null) {
        activate(latest)
      }
    }
  }

  private fun encloses(outer: MinimapHoverTarget, inner: MinimapHoverTarget): Boolean {
    val outerRect = outer.rect
    val innerRect = inner.rect
    return outerRect.height > innerRect.height &&
           outerRect.y <= innerRect.y &&
           outerRect.y + outerRect.height >= innerRect.y + innerRect.height
  }

  private fun activate(target: MinimapHoverTarget) {
    val current = activeTarget
    if (current != null && current.sameAs(target)) {
      pendingActivationJob = null
      pendingTarget = null
      return
    }

    pendingActivationJob = null
    pendingTarget = null
    activeTarget = target
    onStateChanged(activeTarget)
  }

  private fun deactivateNow() {
    pendingTarget = null
    if (activeTarget == null) return
    activeTarget = null
    lastDeactivation = timeSource.markNow()
    onStateChanged(null)
  }

  private fun cancelPendingDeactivation() {
    pendingDeactivationJob?.cancel()
    pendingDeactivationJob = null
  }

  private fun isInReshowWindow(): Boolean {
    val deactivation = lastDeactivation ?: return false
    return deactivation.elapsedNow() < RESHOW_WINDOW
  }

  companion object {
    val INITIAL_HOVER_DELAY: Duration = 300.milliseconds
    val LEAVE_DELAY: Duration = 100.milliseconds
    val RESHOW_WINDOW: Duration = 500.milliseconds
  }
}
