// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.collaboration.ui.util

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EdtImmediate
import com.intellij.openapi.application.UiImmediate
import com.intellij.openapi.util.Key
import com.intellij.ui.ClientProperty
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * What the code of a UI binding touches. It defines the dispatcher of the binding.
 */
@ApiStatus.Internal
enum class BindingAccess {
  /**
   * The binding touches only Swing state. It runs on [Dispatchers.UiImmediate]. This is the default access of a binding.
   */
  SWING,

  /**
   * The binding needs the write-intent lock, for example to create an editor or to change a document. It runs on [Dispatchers.EdtImmediate].
   */
  MODEL,
}

/**
 * Binds UI state to [state]: calls [handler] on the EDT for each value of [state].
 *
 * The current value of [state] is handled before this function returns.
 * The binding takes a state and not any flow, because this start collects in place on the calling thread.
 * A plain flow would run its operators there and ignore the dispatchers of its upstream flows until it suspends.
 * The start in place happens only when the current thread satisfies [access]: the EDT for [BindingAccess.SWING],
 * and the EDT with the write-intent lock for [BindingAccess.MODEL].
 * This start is not queued inside another immediate resumption, which is the difference from an immediate dispatcher.
 * Otherwise, the binding is dispatched, and the first value is handled later.
 * The later values and the cancellation are handled on [Dispatchers.UiImmediate] or [Dispatchers.EdtImmediate].
 * So a cancellation on the EDT stops the binding before `cancel` returns, when the current thread satisfies [access]
 * and no other immediate resumption is active.
 *
 * [handler] is not a suspend function, so it cannot switch the binding to another dispatcher.
 * A binding must be set up on the EDT. A launch outside the EDT logs an error, and the binding is dispatched.
 */
@RequiresEdt
fun <T> CoroutineScope.launchUiBinding(
  state: StateFlow<T>,
  access: BindingAccess = BindingAccess.SWING,
  handler: (T) -> Unit,
): Job =
  launchUiBindingCoroutine(access) {
    state.collect { handler(it) }
  }

/**
 * Launches the coroutine of a UI binding with [block] as its body, with the start and the dispatcher of [launchUiBinding].
 * A binding of this module uses it when a flow and a handler cannot express the binding, for example when it adds and removes a listener.
 *
 * @param context additional context, for example a coroutine name. It must not contain a dispatcher.
 */
@ApiStatus.Obsolete
@RequiresEdt
internal fun CoroutineScope.launchUiBindingCoroutine(
  access: BindingAccess = BindingAccess.SWING,
  context: CoroutineContext = EmptyCoroutineContext,
  block: suspend CoroutineScope.() -> Unit,
): Job {
  val application = ApplicationManager.getApplication()
  val isEdt = application.isDispatchThread
  val startInPlace = when (access) {
    BindingAccess.SWING -> isEdt
    BindingAccess.MODEL -> isEdt && application.isWriteIntentLockAcquired
  }
  val dispatcher = when (access) {
    BindingAccess.SWING -> Dispatchers.UiImmediate
    BindingAccess.MODEL -> Dispatchers.EdtImmediate
  }
  val start = if (startInPlace) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT
  return launch(context + dispatcher, start, block)
}

/**
 * Binds a property of [component] to [state] like [launchUiBinding].
 * [key] identifies the property.
 * See [launchPropertyBindingCoroutine] for a second binding of the same property.
 */
@RequiresEdt
internal fun <T> CoroutineScope.launchPropertyBinding(
  component: JComponent,
  key: Key<Job>,
  state: StateFlow<T>,
  access: BindingAccess = BindingAccess.SWING,
  handler: (T) -> Unit,
): Job =
  launchPropertyBindingCoroutine(component, key, access) {
    state.collect { handler(it) }
  }

/**
 * Launches a binding of a property of [component] like [launchUiBindingCoroutine].
 * [key] identifies the property. The client property of [component] with [key] holds the active binding.
 * When the binding stops, its coroutine clears the client property, so the cleanup runs on the dispatcher of the binding.
 *
 * A new binding of a property replaces the active binding of the same property of the same component.
 * The new binding cancels the earlier one and runs [block] after the earlier binding completes.
 * So the cleanup of the earlier binding cannot overwrite the state of the new one.
 * When the earlier binding does not stop in its cancellation, the first value is handled later.
 */
@RequiresEdt
internal fun CoroutineScope.launchPropertyBindingCoroutine(
  component: JComponent,
  key: Key<Job>,
  access: BindingAccess = BindingAccess.SWING,
  context: CoroutineContext = EmptyCoroutineContext,
  block: suspend CoroutineScope.() -> Unit,
): Job {
  val earlier = ClientProperty.get(component, key)
  earlier?.cancel()
  val job = launchUiBindingCoroutine(access, context) {
    try {
      earlier?.join()
      block()
    }
    finally {
      if (ClientProperty.get(component, key) === currentCoroutineContext().job) {
        ClientProperty.remove(component, key)
      }
    }
  }
  if (job.isActive) {
    ClientProperty.put(component, key, job)
  }
  return job
}
