// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.breakpoints

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.Disposer
import com.intellij.xdebugger.XDebugSessionListener
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XBreakpointListener
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.impl.XDebugSessionImpl
import com.intellij.xdebugger.impl.XDebuggerUtilImpl
import com.intellij.xdebugger.impl.breakpoints.BreakpointsUsageCollector.reportBreakpointVerified
import com.intellij.xdebugger.impl.settings.XDebuggerSettingManagerImpl
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.locks.ReentrantLock
import javax.swing.Icon
import kotlin.concurrent.withLock

/**
 * Tracks breakpoint registration, dependency waits, icons, and error messages for one debug session.
 *
 * The manager calls [XBreakpointHandler.registerBreakpoint] to install a breakpoint
 * and [XBreakpointHandler.unregisterBreakpoint] to remove or disable it.
 * It adds an entry to [registeredBreakpoints] before calling the handler's `registerBreakpoint()`
 * and removes it before `unregisterBreakpoint()`. The entry remains if installation fails.
 * Unregistration only calls the handler if [registeredBreakpoints] contains the breakpoint.
 *
 * A dependency makes one breakpoint (slave) wait until another (master) is hit.
 * [inactiveSlaveBreakpoints] holds the waiting slaves.
 * Mute suppresses all breakpoints; [isBreakpointActive] is `true` for an enabled breakpoint
 * that is neither waiting nor disposed while mute is off.
 *
 * - Initialization adds slaves with supported dependencies to the waiting set and attempts registration of active breakpoints.
 * - For supported dependencies, a new dependency or a slave hit adds the slave to the set and unregisters it with `temporary = true`.
 *   A slave configured to stay enabled remains active after its hit.
 * - A master hit removes waiting slaves with supported dependencies; clearing a dependency removes its slave.
 *   Both paths attempt registration.
 * - [refreshBreakpointDependencies] removes slaves with unsupported dependencies from the set and attempts registration.
 * - Mute and temporary disable of all breakpoints unregister them with `temporary = true` and do not change the set.
 *   When both end, the manager attempts registration again.
 * - An edit, including enabling or disabling, unregisters the breakpoint with `temporary = false` and retries registration.
 *   A deletion unregisters it with `temporary = false`.
 *
 * After `unregisterBreakpoint(temporary = true)`, this manager makes no further calls for the breakpoint until its next registration.
 * A handler that keeps a disabled breakpoint in the debugger must subscribe to [XBreakpointListener] for edits and deletions.
 */
internal class XDebugSessionBreakpointManager(
  private val session: XDebugSessionImpl,
  private val breakpointManager: XBreakpointManagerImpl,
) {
  private val lock = ReentrantLock()

  private val registeredBreakpoints = hashMapOf<XBreakpoint<*>, CustomizedBreakpointPresentation>()
  private val inactiveSlaveBreakpoints = hashSetOf<XBreakpoint<*>>()
  private var breakpointsDisabled = false
  private var breakpointListenerDisposable: Disposable? = null
  private var breakpointsInitialized = false

  fun reset() {
    lock.withLock {
      breakpointsInitialized = false
      clearRegisteredBreakpoints()
    }
    removeBreakpointListeners()
  }

  fun initBreakpoints() {
    lock.withLock {
      LOG.assertTrue(!breakpointsInitialized)
      breakpointsInitialized = true
      var disposable = breakpointListenerDisposable
      if (disposable == null) {
        disposable = Disposer.newDisposable(session.project)
        breakpointListenerDisposable = disposable
        val busConnection = session.project.getMessageBus().connect(disposable)
        busConnection.subscribe(XBreakpointListener.TOPIC, MyBreakpointListener())
        busConnection.subscribe(XDependentBreakpointListener.TOPIC, MyDependentBreakpointListener())
      }
    }

    disableSlaveBreakpoints()
    processAllBreakpoints(register = true, temporary = false)
  }

  private fun disableSlaveBreakpoints() {
    val slaveBreakpoints = breakpointManager.dependentBreakpointManager.allSlaveBreakpoints
    if (slaveBreakpoints.isEmpty()) {
      return
    }

    val breakpointTypes = hashSetOf<XBreakpointType<*, *>?>()
    for (handler in session.debugProcess.breakpointHandlers) {
      breakpointTypes.add(XDebuggerUtil.getInstance().findBreakpointType(handler.breakpointTypeClass))
    }
    val supportedBreakpoints = slaveBreakpoints.filter { it.type in breakpointTypes && isDependencySupported(it) }
    lock.withLock {
      inactiveSlaveBreakpoints.addAll(supportedBreakpoints)
    }
  }

  private fun <B : XBreakpoint<*>> processBreakpoints(
    handler: XBreakpointHandler<*>,
    register: Boolean,
    temporary: Boolean,
  ) {
    @Suppress("UNCHECKED_CAST")
    handler as XBreakpointHandler<B>
    val breakpoints = breakpointManager.getBreakpoints<B>(handler.breakpointTypeClass)
    for (b in breakpoints) {
      handleBreakpoint(handler, b, register, temporary)
    }
  }

  private fun <B : XBreakpoint<*>> handleBreakpoint(
    handler: XBreakpointHandler<B>,
    b: B,
    register: Boolean,
    temporary: Boolean,
  ) {
    if (register) {
      lock.withLock {
        if (!isBreakpointActive(b) || b in registeredBreakpoints) return
        registeredBreakpoints[b] = CustomizedBreakpointPresentation()
      }
      if (b is XLineBreakpoint<*>) {
        updateBreakpointPresentation(b, b.getType().pendingIcon, null)
      }
      handler.registerBreakpoint(b)
    }
    else {
      val removed = lock.withLock { registeredBreakpoints.remove(b) != null }
      if (removed) {
        handler.unregisterBreakpoint(b, temporary)
      }
    }
  }

  fun getBreakpointPresentation(breakpoint: XBreakpoint<*>): CustomizedBreakpointPresentation? = lock.withLock {
    registeredBreakpoints[breakpoint]
  }

  private fun processAllHandlers(breakpoint: XBreakpoint<*>, register: Boolean, temporary: Boolean = false) {
    for (handler in session.debugProcess.breakpointHandlers) {
      processBreakpoint(breakpoint, handler, register, temporary)
    }
  }

  private fun <B : XBreakpoint<*>> processBreakpoint(
    breakpoint: B,
    handler: XBreakpointHandler<*>,
    register: Boolean,
    temporary: Boolean,
  ) {
    val type = breakpoint.type
    if (handler.breakpointTypeClass == type.javaClass) {
      @Suppress("UNCHECKED_CAST")
      handleBreakpoint(handler as XBreakpointHandler<B>, breakpoint, register, temporary)
    }
  }

  fun isBreakpointActive(b: XBreakpoint<*>): Boolean = lock.withLock {
    !session.sessionData.isBreakpointsMuted && b.isEnabled && b !in inactiveSlaveBreakpoints && !(b as XBreakpointBase<*, *, *>).isDisposed
  }

  fun refreshBreakpointDependencies() {
    val breakpoints = lock.withLock {
      val unsupported = inactiveSlaveBreakpoints.filter { !isDependencySupported(it) }
      inactiveSlaveBreakpoints.removeAll(unsupported)
      if (!breakpointsInitialized || breakpointsDisabled) emptyList() else unsupported
    }
    for (breakpoint in breakpoints) {
      processAllHandlers(breakpoint, register = true)
    }
  }

  private fun isDependencySupported(breakpoint: XBreakpoint<*>): Boolean {
    @Suppress("UNCHECKED_CAST")
    val type = breakpoint.type as XBreakpointType<XBreakpoint<*>, *>
    return type.getDependencyUnsupportedReason(breakpoint) == null
  }

  fun areBreakpointsMuted(): Boolean = lock.withLock {
    session.sessionData.isBreakpointsMuted
  }

  fun getBreakpointsMutedFlow(): StateFlow<Boolean> = session.sessionData.breakpointsMutedFlow

  fun setBreakpointMuted(muted: Boolean): Boolean {
    val trigger = lock.withLock {
      if (session.sessionData.isBreakpointsMuted == muted) return false
      session.sessionData.isBreakpointsMuted = muted
      !breakpointsDisabled
    }
    if (trigger) {
      processAllBreakpoints(register = !muted, temporary = muted)
    }
    return true
  }

  private fun processAllBreakpoints(register: Boolean, temporary: Boolean) {
    for (handler in session.debugProcess.breakpointHandlers) {
      processBreakpoints<XBreakpoint<*>>(handler, register, temporary)
    }
  }

  fun setBreakpointsDisabledTemporarily(disabled: Boolean) {
    lock.withLock {
      if (breakpointsDisabled == disabled) return
      breakpointsDisabled = disabled
    }
    if (!areBreakpointsMuted()) {
      processAllBreakpoints(register = !disabled, temporary = disabled)
    }
  }

  fun updateBreakpointPresentation(
    breakpoint: XBreakpoint<*>,
    icon: Icon?,
    errorMessage: String?,
  ) {
    lock.withLock {
      val presentation = registeredBreakpoints[breakpoint] ?: return
      if (Comparing.equal<Icon?>(presentation.icon, icon)
          && Comparing.strEqual(presentation.errorMessage, errorMessage)) {
        return
      }

      presentation.errorMessage = errorMessage
      presentation.icon = icon

      val timestamp = presentation.timestamp
      if (timestamp != 0L && XDebuggerUtilImpl.getVerifiedIcon(breakpoint) == icon) {
        val delay = System.currentTimeMillis() - timestamp
        presentation.timestamp = 0
        reportBreakpointVerified(breakpoint, delay)
      }
    }
    if (breakpoint is XBreakpointBase<*, *, *>) {
      breakpoint.fireBreakpointPresentationUpdated(session)
    }
  }

  fun handleTemporaryBreakpointHit(breakpoint: XBreakpoint<*>?) {
    session.addSessionListener(object : XDebugSessionListener {
      private fun removeBreakpoint() {
        session.removeSessionListener(this)
        XDebuggerUtil.getInstance().removeBreakpoint(session.project, breakpoint)
      }

      override fun sessionResumed() {
        removeBreakpoint()
      }

      override fun sessionStopped() {
        removeBreakpoint()
      }
    })
  }

  fun processDependencies(breakpoint: XBreakpoint<*>) {
    val dependentBreakpointManager = breakpointManager.dependentBreakpointManager
    if (!dependentBreakpointManager.isMasterOrSlave(breakpoint)) return

    val breakpoints = dependentBreakpointManager.getSlaveBreakpoints(breakpoint).filter { isDependencySupported(it) }
    lock.withLock {
      inactiveSlaveBreakpoints.removeAll(breakpoints)
    }
    for (slaveBreakpoint in breakpoints) {
      processAllHandlers(slaveBreakpoint, register = true)
    }

    if (isDependencySupported(breakpoint) && dependentBreakpointManager.getMasterBreakpoint(breakpoint) != null &&
        !dependentBreakpointManager.isLeaveEnabled(breakpoint)) {
      val added = lock.withLock { inactiveSlaveBreakpoints.add(breakpoint) }
      if (added) {
        processAllHandlers(breakpoint, register = false, temporary = true)
      }
    }
  }

  fun unmuteOnStop() {
    if (XDebuggerSettingManagerImpl.getInstanceImpl().generalSettings.isUnmuteOnStop) {
      lock.withLock {
        session.sessionData.isBreakpointsMuted = false
      }
    }
  }

  fun clearRegisteredBreakpoints() {
    lock.withLock {
      registeredBreakpoints.clear()
    }
  }

  fun removeBreakpointListeners() {
    val disposable = lock.withLock {
      val current = breakpointListenerDisposable
      breakpointListenerDisposable = null
      current
    }
    if (disposable != null) {
      Disposer.dispose(disposable)
    }
  }

  fun isInactiveSlaveBreakpoint(breakpoint: XBreakpoint<*>): Boolean = lock.withLock {
    breakpoint in inactiveSlaveBreakpoints
  }

  private inner class MyBreakpointListener : XBreakpointListener<XBreakpoint<*>> {
    override fun breakpointAdded(breakpoint: XBreakpoint<*>) {
      if (processAdd(breakpoint)) {
        lock.withLock {
          val presentation = registeredBreakpoints[breakpoint] ?: return@withLock
          if (XDebuggerUtilImpl.getVerifiedIcon(breakpoint) == presentation.icon) {
            reportBreakpointVerified(breakpoint, 0)
          }
          else {
            presentation.timestamp = System.currentTimeMillis()
          }
        }
      }
    }

    override fun breakpointRemoved(breakpoint: XBreakpoint<*>) {
      session.checkActiveNonLineBreakpointOnRemoval(breakpoint)
      processAllHandlers(breakpoint, register = false)
    }

    private fun processAdd(breakpoint: XBreakpoint<*>): Boolean {
      lock.withLock {
        if (breakpointsDisabled || breakpoint in registeredBreakpoints) return false
      }
      processAllHandlers(breakpoint, register = true)
      return true
    }

    override fun breakpointChanged(breakpoint: XBreakpoint<*>) {
      processAllHandlers(breakpoint, register = false)
      processAdd(breakpoint)
    }
  }

  private inner class MyDependentBreakpointListener : XDependentBreakpointListener {
    override fun dependencySet(slave: XBreakpoint<*>, master: XBreakpoint<*>) {
      if (!isDependencySupported(slave)) return
      val added = lock.withLock { inactiveSlaveBreakpoints.add(slave) }
      if (added) {
        processAllHandlers(slave, register = false, temporary = true)
      }
    }

    override fun dependencyCleared(breakpoint: XBreakpoint<*>) {
      val removed = lock.withLock { inactiveSlaveBreakpoints.remove(breakpoint) }
      if (removed) {
        processAllHandlers(breakpoint, register = true)
      }
    }
  }

  companion object {
    private val LOG = logger<XDebugSessionBreakpointManager>()
  }
}
