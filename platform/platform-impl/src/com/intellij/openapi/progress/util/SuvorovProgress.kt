// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.progress.util

import com.intellij.CommonBundle
import com.intellij.diagnostic.LoadingState
import com.intellij.diagnostic.PerformanceWatcher
import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.actions.RevealFileAction
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadWriteActionSupport
import com.intellij.openapi.application.impl.InternalThreading
import com.intellij.openapi.application.rw.PlatformReadWriteActionSupport
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.util.ui.NiceOverlayUi
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.KeyStrokeAdapter
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.application
import com.intellij.util.ui.EDT
import com.intellij.util.ui.GraphicsUtil
import kotlinx.coroutines.Deferred
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.AWTEvent
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JRootPane
import javax.swing.SwingUtilities

/**
 * The IDE needs to run certain AWT events as soon as possible.
 * This class handles the situation where the IDE is frozen on acquisition of a lock, and instead of waiting for lock permit,
 * it dispatches certain events.
 *
 * The types of events are described here: [com.intellij.openapi.progress.util.EventStealer.isUrgentInvocationEvent].
 * One of these events is [com.intellij.openapi.application.ThreadingSupport.RunnableWithTransferredWriteAction],
 * which is used to perform `invokeAndWait` from inside a background write action (see [com.intellij.util.concurrency.TransferredWriteActionService.runOnEdtWithTransferredWriteActionAndWait])
 *
 * It is relevant for the following scenario
 * ```kotlin
 * // bgt
 * writeAction { Thread.sleep(100000) } // some intensive work in background
 *
 * // edt
 * ReadAction.run {} // blocked until write lock is released
 * ```
 *
 * If the freeze lasts too long, the IDE will show a "modal" progress indicator and drop accumulated input events.
 *
 * The name of this class is an allusion to [PotemkinProgress] (which in turn was named after [Potemkin villages](https://en.wikipedia.org/wiki/Potemkin_village)).
 * It is named after Alexander Suvorov, who shared the same occupation as Grigory Potemkin
 */
@ApiStatus.Internal
object SuvorovProgress {

  private val awtComponentLock = (object : Component() {}).treeLock

  @Volatile
  private lateinit var eternalStealer: EternalEventStealer

  // exposed in a field for debugging
  @Volatile
  private var stealer: EventStealer? = null

  fun init(disposable: Disposable) {
    eternalStealer = EternalEventStealer(disposable)
  }

  private val title: AtomicReference<@Nls String?> = AtomicReference()

  // a counter that is incremented each time SuvorovProgress _technically_ appears and disappears, even without the freeze popup UI.
  // even values correspond to the dormant state (EDT is free from blocking on the lock), odd values correspond to the active state (UI is currently shown)
  private val counter: AtomicLong = AtomicLong()

  // the nesting depth of dispatchEventsUntilComputationCompletes.
  // only the EDT enters it, and a positive value means the EDT waits for a lock permit
  private val nestingDepth: AtomicInteger = AtomicInteger()

  fun <T> withProgressTitle(title: String, action: () -> T): T {
    val oldTitle = this.title.getAndSet(title)
    try {
      return action()
    }
    finally {
      this.title.set(oldTitle)
    }
  }

  /**
   * We have a major conceptual problem -- many rendering computations are executing under [Component.treeLock],
   * where they access PSI and consequently they acquire read action.
   * At the same time, some computations inside read actions initialize Swing components which internally also acquire [Component.treeLock]
   *
   * This results in a deadlock caused by the incorrect order of locks.
   * This is particularly actual with the background write action which can stall of read actions.
   *
   * Too many clients already rely on this behavior, so we solve the problem for this particular pair of locks:
   * when we detect such situation, we forcefully retry the pending background write action -- after release of pending WA,
   * some read actions can progress, including the one on EDT.
   *
   * See IJPL-211485
   *
   * The returned token enables the suspended EDT write actions back.
   * It is empty when the [ReadWriteActionSupport] service is not created yet.
   */
  private fun tryProgressWithPendingBackgroundWriteAction(): AccessToken {
    val application = ApplicationManager.getApplication()
    val rwService = application.serviceIfCreated<ReadWriteActionSupport>() as? PlatformReadWriteActionSupport
                    ?: return AccessToken.EMPTY_ACCESS_TOKEN
    if (Thread.holdsLock(awtComponentLock)) {
      rwService.signalBackgroundWriteActionNeedsToBeRetried()
    }
    return rwService.denySuspendedEdtWriteActions()
  }

  fun dispatchImportantEvents() {
    require(EDT.isCurrentThreadEdt()) { "Synchronous dispatch of important events must be performed on EDT" }
    do {
      val dispatchResult = eternalStealer.dispatchExistingEvent(0, null)
    } while (dispatchResult == EternalEventStealer.DispatchResult.EVENT_PROCESSED)
  }

  @JvmStatic
  fun dispatchEventsUntilComputationCompletes(awaitedValue: Deferred<*>) {
    counter.incrementAndGet()
    nestingDepth.incrementAndGet()
    var suspendedWriteActions = AccessToken.EMPTY_ACCESS_TOKEN
    try {
      val showingDelay = Registry.get("ide.suvorov.progress.showing.delay.ms").asInteger()

      suspendedWriteActions = tryProgressWithPendingBackgroundWriteAction()

      processInvocationEventsWithoutDialog(awaitedValue, showingDelay)

      if (awaitedValue.isCompleted) {
        return
      }

      LifecycleUsageTriggerCollector.onFreezePopupShown()

      // in tests, there is no UI scale, but we still want to run SuvorovProgress
      val isScaleInitialized = (application.isUnitTestMode || JBUIScale.isInitialized())

      val value = if (!LoadingState.COMPONENTS_LOADED.isOccurred || !isScaleInitialized) {
        "None"
      }
      else {
        Registry.get("ide.suvorov.progress.kind").selectedOption
      }
      when (value) {
        "None" -> processInvocationEventsWithoutDialog(awaitedValue, Int.MAX_VALUE)
        "NiceOverlay" -> {
          try {
            val currentFocusedPane = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow?.let(SwingUtilities::getRootPane)
            // IJPL-203107 in remote development, there is no graphics for a component
            if (currentFocusedPane == null || GraphicsUtil.safelyGetGraphics(currentFocusedPane) == null) {
              // can happen also in tests
              processInvocationEventsWithoutDialog(awaitedValue, Int.MAX_VALUE)
            }
            else if (title.get() != null) {
              showPotemkinProgress(awaitedValue, true)
            } else {
              showNiceOverlay(awaitedValue, currentFocusedPane)
            }
          } catch (e: Throwable) {
            logErrorReliably(e)
            // we still must wait for deferred with the processing of transferred events.
            processInvocationEventsWithoutDialog(awaitedValue, Int.MAX_VALUE)
          }
        }
        "Bar", "Overlay" -> showPotemkinProgress(awaitedValue, isBar = value == "Bar")
        else -> throw IllegalArgumentException("Unknown value for registry key `ide.freeze.fake.progress.kind`: $value")
      }
    } finally {
      try {
        // paranoia: let's dispatch all accumulated events right here
        processAllExistingEventsInEternalStealer()
      }
      finally {
        nestingDepth.decrementAndGet()
        suspendedWriteActions.close()
        counter.incrementAndGet()
      }
    }
  }

  private fun showNiceOverlay(awaitedValue: Deferred<*>, rootPane: JRootPane) {
    val niceOverlay = NiceOverlayUi(rootPane, false)

    val disposable = Disposer.newDisposable()
    val stealer = EventStealer(disposable, true) { event ->
      var dumpThreads = false
      if (event is MouseEvent && event.id == MouseEvent.MOUSE_CLICKED) {
        event.consume()
        val reaction = niceOverlay.mouseClicked(event.point)
        when (reaction) {
          NiceOverlayUi.ClickOutcome.DUMP_THREADS -> dumpThreads = true
          NiceOverlayUi.ClickOutcome.CLOSED, NiceOverlayUi.ClickOutcome.NOTHING -> Unit
        }
      }
      if (event is MouseEvent && event.id == MouseEvent.MOUSE_MOVED) {
        event.consume()
        niceOverlay.mouseMoved(event.point)
      }
      if (event is KeyEvent && niceOverlay.dumpThreadsButtonShortcut == KeyStrokeAdapter.getDefaultKeyStroke(event)?.let { KeyboardShortcut(it, null) }) {
        event.consume()
        dumpThreads = true
      }
      if (dumpThreads) {
        ApplicationManager.getApplication().executeOnPooledThread(Runnable {
          val dumpFile = PerformanceWatcher.getInstance().dumpThreads("freeze-popup", true, false)
          if (dumpFile != null) {
            if (Files.exists(dumpFile)) {
              RevealFileAction.openFile(dumpFile)
            }
            else {
              logger<SuvorovProgress>().error("Failed to dump threads to $dumpFile")
            }
          }
        })
      }
    }
    this.stealer = stealer

    repostAllEvents()
    var oldTimestamp = System.currentTimeMillis()
    try {
      awaitedValue.invokeOnCompletion {
        stealer.ping()
      }
      while (!awaitedValue.isCompleted) {
        val newTimestamp = System.currentTimeMillis()
        if (newTimestamp - oldTimestamp >= 10) {
          // we do not want to redraw the UI too frequently
          oldTimestamp = newTimestamp
          niceOverlay.redrawMainComponent()
        }
        stealer.dispatchEvents(0)
        processAllExistingEventsInEternalStealer()
        stealer.waitForPing(10_000)
      }
    }
    finally {
      this.stealer = null
      niceOverlay.close()
      Disposer.dispose(disposable)
      stealer.dispatchAllExistingEvents()
    }
  }

  private fun showPotemkinProgress(awaitedValue: Deferred<*>, isBar: Boolean) {
    val title = this.title.get()
    val stealer: EventStealer
    val progress = if (title != null || isBar) {
      val progress = PotemkinProgress(title ?: CommonBundle.message("title.long.non.interactive.progress"), null, null, null, true)
      stealer = progress.eventStealer
      progress
    }
    else {
      val window = SwingUtilities.getRootPane(KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner)
      val progress = PotemkinOverlayProgress(window, false, true)
      stealer = progress.eventStealer
      progress
    }.apply {
      setDelayInMillis(0)
      repostAllEvents()
    }
    progress.start()
    try {
      awaitedValue.invokeOnCompletion {
        stealer.ping()
      }
      do {
        if (progress is PotemkinProgress) {
          progress.dispatchAllInvocationEvents()
        }
        else if (progress is PotemkinOverlayProgress) {
          progress.dispatchAllInvocationEvents()
        }
        progress.interact()
        processAllExistingEventsInEternalStealer()
        stealer.waitForPing(100)
      }
      while (!awaitedValue.isCompleted)
    }
    finally {
      // we cannot acquire WI on closing
      if (progress is PotemkinProgress) {
        progress.dialog.getPopup()?.setShouldUseWriteIntentReadAction(false)
        progress.dialog.hideImmediately()
        // it is important to dispose the progress first so that it stops stealing events
        Disposer.dispose(progress)
        progress.dispatchAllInvocationEvents()
        progress.processFinish()
      }
      progress.stop()
    }
  }

  private fun processInvocationEventsWithoutDialog(awaitedValue: Deferred<*>, showingDelay: Int) {
    eternalStealer.dispatchAllEventsForTimeout(showingDelay.toLong(), awaitedValue)
  }

  private fun processAllExistingEventsInEternalStealer() {
    @Suppress("ControlFlowWithEmptyBody")
    while (eternalStealer.dispatchExistingEvent(0, null) != EternalEventStealer.DispatchResult.NO_EVENT_PROCESSED) {
    }
  }

  data class CounterStamp(val counter: Long) {
    fun wasShownSince(other: CounterStamp): Boolean {
      return counter > other.counter
    }
  }

  /**
   * Tells if the current thread already runs [dispatchEventsUntilComputationCompletes].
   *
   * The EDT waits for a lock permit in this state, and [EventStealer] dispatches an urgent AWT event.
   * A lock acquisition in such an event starts a nested SuvorovProgress.
   * The EDT then stays in the nested wait until the outer permit arrives, and the IDE freezes.
   * A client that the stealer can dispatch must cancel its work and not acquire a lock.
   */
  fun isOnStack(): Boolean = EDT.isCurrentThreadEdt() && nestingDepth.get() > 0

  /**
   * Returns an object that encapsulates the number of times the Freeze Popup was shown (or was going to be shown) since the last call to this method.
   */
  fun currentFreezePopupStamp(): CounterStamp {
    return CounterStamp(counter.get())
  }
}

/**
 * High-performance interceptor of AWT events
 *
 * We instantiate this stealer and register it as postEventHook once to avoid complex interaction with Disposer on each entry to SuvorovProgress.
 * The goal of this class is to process very urgent AWT events despite the IDE being frozen.
 * One needs to be careful to maintain keep AWT events in the order they were posted.
 */
private class EternalEventStealer(disposable: Disposable) {
  private var counter = 0
  private val specialEvents = LinkedBlockingQueue<ForcedEvent>()

  init {
    IdeEventQueue.getInstance().addPostEventListener(
      { event ->
        if (event is InternalThreading.TransferredWriteActionEvent) {
          specialEvents.add(TransferredWriteActionWrapper(event))
        }
        false
      }, disposable)
  }

  fun dispatchAllEventsForTimeout(timeoutMillis: Long, deferred: Deferred<*>) {
    val initialMark = System.nanoTime()

    val id = counter++
    deferred.invokeOnCompletion {
      specialEvents.add(TerminalEvent(id))
    }

    while (true) {
      val currentMark = System.nanoTime()
      val elapsedSinceStartNanos = currentMark - initialMark
      val toSleep = timeoutMillis - (elapsedSinceStartNanos / 1_000_000)
      if (toSleep <= 0) {
        return
      }
      if (deferred.isCompleted) {
        return
      }
      val dispatchResult = dispatchExistingEvent(toSleep, id)
      if (dispatchResult == DispatchResult.CAN_RETURN) {
        return
      }
    }
  }

  enum class DispatchResult {
    EVENT_PROCESSED, CAN_RETURN, NO_EVENT_PROCESSED
  }

  /**
   * This function is a workaround to a very tricky problem where some events do not reach the EventQueue (IJPL-223355),
   * resulting in a deadlock because EDT cannot progress without these events.
   * According to the logs, these events reach [com.intellij.openapi.progress.util.EternalEventStealer],
   * so we are able to introspect the eternal stealer and execute these events.
   */
  fun dispatchExistingEvent(timeoutMillis: Long, terminalId: Int?): DispatchResult {
    try {
      return when (val event = specialEvents.poll() ?: specialEvents.poll(timeoutMillis, TimeUnit.MILLISECONDS)) {
        is TerminalEvent -> {
          // return only if we get the event for the right id
          if (event.id == terminalId) {
            DispatchResult.CAN_RETURN
          } else {
            DispatchResult.EVENT_PROCESSED
          }
        }
        is TransferredWriteActionWrapper -> try {
          event.event.execute()
          DispatchResult.EVENT_PROCESSED
        } catch (e: Throwable) {
          logErrorReliably(e)
          DispatchResult.EVENT_PROCESSED
        }
        null -> {
          DispatchResult.NO_EVENT_PROCESSED
        }
      }
    } catch (_ : InterruptedException) {
      // we still return locking result regardless of interruption
      Thread.currentThread().interrupt()
      return DispatchResult.EVENT_PROCESSED
    }
  }
}

private fun logErrorReliably(e: Throwable) {
  try {
    if (!Logger.shouldRethrow(e)) {
      logger<SuvorovProgress>().error(e)
    }
  } catch (_ : Throwable) {
    // protection against rethrowing by logger
  }
}

private sealed interface ForcedEvent

private class TerminalEvent(val id: Int) : ForcedEvent

@JvmInline
private value class TransferredWriteActionWrapper(val event: InternalThreading.TransferredWriteActionEvent) : ForcedEvent

/**
 * Protection against race condition: imagine someone posted an event that wants lock, and then they post [TransferredWriteActionWrapper].
 * The second event will go into the main event queue because event stealer was not installed, but we need to execute it very quickly.
 */
private fun repostAllEvents() {
  val queue = IdeEventQueue.getInstance()
  val events = ArrayList<AWTEvent>()
  val topEvent = IdeEventQueue.getInstance().trueCurrentEvent
  if (EventStealer.isUrgentInvocationEvent(topEvent)) {
    events.add(IdeEventQueue.getInstance().trueCurrentEvent)
  }
  while (true) {
    queue.peekEvent() ?: break
    val actualEvent = queue.nextEvent
    events.add(actualEvent)
  }
  var i = 0
  while (i < events.size) {
    queue.doPostEvent(events[i++], true)
  }
}