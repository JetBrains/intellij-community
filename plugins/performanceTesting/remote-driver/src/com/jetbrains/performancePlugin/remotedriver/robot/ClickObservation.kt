// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.remotedriver.robot

import com.intellij.openapi.application.ModalityStateListener
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.AbstractButton
import javax.swing.JPopupMenu
import javax.swing.MenuElement
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.time.Duration

/** The display scaling can round the screen point of a native event. */
private const val POINT_TOLERANCE = 2

/**
 * Observes one click at the component level as an [AWTEventListener], and in the IDE event queue through [queueDispatchStarted].
 * When a press or a release reaches the queue but no component, an IDE event dispatcher consumed it.
 * A consumed event never confirms the click, with one exception.
 * `IdeGlassPaneImpl` sends a press and its release over the selection of a `DnDAware` component to the mouse listeners of the component.
 * It gives the queue press itself to the AWT listeners, and then a release that no component receives is not consumed.
 *
 * A component can repost the press to a descendant that it creates, for example a table to its cell editor.
 * The release can then reach any recipient of the press, and it matches that press.
 *
 * If a popup trigger opens a menu on press, the release can complete the click in that menu or its window.
 *
 * An AWT listener before this one can run a nested event loop for the press, for example to fill a component popup menu.
 * The loop delivers the release and the clicked event before the press reaches the component.
 * The press then confirms the click if it reaches the recipient of these events before its queue dispatch ends.
 *
 * A modal context that opens after the press owns the release, and a modal progress pump consumes it before the dispatch.
 * Such a modal entry confirms a click that is not strict when the press reached the target and no release reached the IDE.
 * [modalConfirmation] names that modal entry.
 *
 * @param deepestComponentAt finds the deepest component under the point of a queue event.
 * @param isOverDnDSelection tells if the point of a queue event is over the selection of a `DnDAware` component.
 */
internal class ClickObservation(
  private val target: Component,
  val screenPoint: Point,
  private val button: Int,
  private val count: Int,
  private val strict: Boolean,
  private val deepestComponentAt: (MouseEvent) -> Component?,
  private val isOverDnDSelection: (MouseEvent) -> Boolean,
  private val isTargetShowing: () -> Boolean = target::isShowing,
) : AWTEventListener, ModalityStateListener {
  private val targetName = describe(target)
  private val context = with(KeyboardFocusManager.getCurrentKeyboardFocusManager()) {
    val window = target as? Window ?: SwingUtilities.getWindowAncestor(target)
    "bounds=${target.bounds}, showing=${target.isShowing}, enabled=${target.isEnabled}, " +
    "window=${describe(window)}, activeWindow=${describe(activeWindow)}, focusOwner=${describe(focusOwner)}"
  }
  private val completed = CountDownLatch(1)
  private val lastEvents = mutableMapOf<Int, String>()
  private val lastQueueEvents = mutableMapOf<Int, String>()
  /** The mouse recipient under the point of each counted press and release that reached the IDE event queue. */
  private val queued = mutableMapOf<Int, Component?>()
  /** The types of the counted events that reached a component. */
  private val received = mutableSetOf<Int>()
  /** The counted press that reached the IDE event queue over the selection of a `DnDAware` component. */
  private var dndPress: MouseEvent? = null
  /** The AWT listeners received [dndPress] itself, so `IdeGlassPaneImpl` handled the press and the release. */
  private var glassPanePressed = false
  /** The counted press while the IDE event queue dispatches it. */
  private var pressInDispatch: MouseEvent? = null
  /** The recipient of the counted release that a nested event loop delivered before [pressInDispatch] reached a component. */
  private var nestedRelease: Component? = null
  /** A nested event loop delivered the counted clicked event to the target before [pressInDispatch] reached a component. */
  private var nestedClickOnTarget = false
  /** The last recipient of the counted press. */
  private var pressed: Component? = null
  /** Every recipient of the counted press. */
  private val pressRecipients = mutableSetOf<Component>()
  private var menuPathBeforePress: Array<MenuElement>? = null
  private var pressedOnTarget = false
  private var sawTargetEvent = false
  private var otherRecipient: String? = null

  /** The reason of a click that a modal entry confirmed. It is `null` when the mouse events confirmed the click. */
  var modalConfirmation: String? = null
    @Synchronized get
    private set

  val delivered: Boolean get() = completed.count == 0L

  val missed: Boolean
    @Synchronized get() = otherRecipient != null && !sawTargetEvent

  @Synchronized
  override fun eventDispatched(event: AWTEvent) {
    if (event !is MouseEvent || !isClickEvent(event)) return
    val source = event.component ?: return
    lastEvents[event.id] = record(event)
    if (!isCounted(event)) {
      if (event.id == MouseEvent.MOUSE_RELEASED && source in pressRecipients) {
        pressed = null
        pressRecipients.clear()
      }
      return
    }

    received.add(event.id)
    val onTarget = isRecipient(source)
    if (onTarget) sawTargetEvent = true
    if (event.id != MouseEvent.MOUSE_PRESSED && pressInDispatch != null && MouseEvent.MOUSE_PRESSED !in received) {
      if (event.id == MouseEvent.MOUSE_RELEASED) nestedRelease = source else nestedClickOnTarget = onTarget
      return
    }
    when (event.id) {
      MouseEvent.MOUSE_PRESSED -> {
        pressed = source
        pressRecipients.add(source)
        if (onTarget) pressedOnTarget = true
        if (event === dndPress) glassPanePressed = true
        menuPathBeforePress = if (onTarget && !strict && event.isPopupTrigger) {
          MenuSelectionManager.defaultManager().selectedPath
        }
        else null
        val nestedClick = if (strict) nestedClickOnTarget && !isConsumed(MouseEvent.MOUSE_RELEASED) else nestedRelease === source
        if (onTarget && nestedClick) completed.countDown()
      }
      MouseEvent.MOUSE_RELEASED -> {
        if (source in pressRecipients) {
          if (!onTarget) otherRecipient = describe(source)
          else if (!strict) completed.countDown()
        }
        else if (releasedInOpenedMenu(source)) completed.countDown()
        pressed = null
        pressRecipients.clear()
        confirmIfTargetGone()
      }
      MouseEvent.MOUSE_CLICKED ->
        if (onTarget && !isConsumed(MouseEvent.MOUSE_PRESSED) && !isConsumed(MouseEvent.MOUSE_RELEASED)) completed.countDown()
    }
  }

  private fun releasedInOpenedMenu(source: Component): Boolean {
    val before = menuPathBeforePress ?: return false
    val press = pressed ?: return false
    val releaseWindow = source as? Window ?: SwingUtilities.getWindowAncestor(source)
    return MenuSelectionManager.defaultManager().selectedPath.any { element ->
      val menu = element as? JPopupMenu ?: return@any false
      val invoker = menu.invoker ?: return@any false
      if (menu in before || !SwingUtilities.isDescendingFrom(press, invoker)) return@any false

      // A heavyweight popup can receive the release on its window.
      SwingUtilities.isDescendingFrom(source, menu) ||
      (releaseWindow != null && releaseWindow === SwingUtilities.getWindowAncestor(menu) &&
       releaseWindow !== SwingUtilities.getWindowAncestor(press))
    }
  }

  @Synchronized
  override fun beforeModalityStateChanged(entering: Boolean, modalEntity: Any) {
    if (entering && !strict && pressedOnTarget && MouseEvent.MOUSE_RELEASED !in queued && MouseEvent.MOUSE_RELEASED !in received) {
      if (!delivered) {
        val entity = if (modalEntity is Component) describe(modalEntity) else modalEntity.javaClass.name
        modalConfirmation = "Confirmed the click on $targetName without its release. The press reached the target, " +
                            "and the modal context of $entity opened before the IDE event queue dispatched the release"
      }
      completed.countDown()
    }
  }

  /** Call it on the EDT before the IDE event queue dispatches the event. */
  @Synchronized
  fun queueDispatchStarted(event: AWTEvent) {
    if (event !is MouseEvent || !isClickEvent(event)) return
    lastQueueEvents[event.id] = record(event)
    if (event.id == MouseEvent.MOUSE_CLICKED || !isCounted(event)) return
    queued[event.id] = mouseRecipientAt(event)
    if (event.id == MouseEvent.MOUSE_PRESSED) {
      dndPress = event.takeIf(isOverDnDSelection)
      pressInDispatch = event
    }
  }

  /** Call it on the EDT after the IDE event queue dispatches the event. */
  @Synchronized
  fun queueDispatchFinished(event: AWTEvent) {
    if (event !== pressInDispatch) return
    pressInDispatch = null
    nestedRelease = null
    nestedClickOnTarget = false
  }

  /**
   * Call it on the EDT. It confirms the click when the press reached a recipient of the target and the target is not showing.
   * This applies to a strict click too.
   */
  @Synchronized
  fun confirmIfTargetGone() {
    if (pressedOnTarget && !isTargetShowing()) completed.countDown()
  }

  private fun isConsumed(id: Int): Boolean =
    id in queued && id !in received && !(id == MouseEvent.MOUSE_RELEASED && glassPanePressed)

  /**
   * Goes up from the deepest component to the first component with mouse listeners.
   * `LightweightDispatcher` selects the recipient in a similar way. Without such a component, the result is the deepest component.
   */
  private fun mouseRecipientAt(event: MouseEvent): Component? {
    val deepest = deepestComponentAt(event)
    return generateSequence(deepest) { if (it is Window) null else it.parent }.firstOrNull(::hasMouseListeners) ?: deepest
  }

  private fun hasMouseListeners(component: Component): Boolean =
    component.mouseListeners.isNotEmpty() || component.mouseMotionListeners.isNotEmpty() || component.mouseWheelListeners.isNotEmpty()

  private fun isClickEvent(event: MouseEvent): Boolean = when (event.id) {
    MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED -> true
    else -> false
  }

  private fun isCounted(event: MouseEvent): Boolean = event.button == button && event.clickCount >= count && isAtClickPoint(event)

  private fun isAtClickPoint(event: MouseEvent): Boolean {
    val location = event.locationOnScreen
    return abs(location.x - screenPoint.x) <= POINT_TOLERANCE && abs(location.y - screenPoint.y) <= POINT_TOLERANCE
  }

  private fun isRecipient(source: Component): Boolean {
    if (source === target) return true
    if (strict && target.mouseListeners.isNotEmpty()) return false
    if (SwingUtilities.isDescendingFrom(source, target)) return true
    var child = target
    while (!hasMouseListeners(child)) {
      child = child.parent ?: return false
      if (child === source) return true
    }
    return false
  }

  fun awaitDelivery(timeout: Duration) {
    completed.await(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
  }

  @Synchronized
  fun verify(failOnUnconfirmed: Boolean, warn: (String) -> Unit) {
    if (delivered) return
    val message = diagnostics()
    check(!missed && !failOnUnconfirmed) { message }
    warn(message)
  }

  @Synchronized
  fun diagnostics(): String {
    val unconfirmed = "Could not confirm the click on $targetName"
    val reason = when {
      missed -> "Click was unsuccessful on $targetName. The press and release went to $otherRecipient"
      MouseEvent.MOUSE_PRESSED !in queued && MouseEvent.MOUSE_PRESSED !in received ->
        "$unconfirmed. No matching press reached the IDE event queue, so the input is lost. " +
        "For example, another window is on top, or the IDE does not have the OS focus"
      isConsumed(MouseEvent.MOUSE_PRESSED) -> "$unconfirmed. ${consumed("press", MouseEvent.MOUSE_PRESSED)}"
      isConsumed(MouseEvent.MOUSE_RELEASED) -> "$unconfirmed. ${consumed("release", MouseEvent.MOUSE_RELEASED)}"
      else -> unconfirmed
    }
    val expected = if (strict) "MOUSE_CLICKED" else "press and release, or MOUSE_CLICKED"
    return "$reason. Expected $expected within $POINT_TOLERANCE px of screen point $screenPoint, button=$button, clickCount>=$count. " +
           "Before the click: $context. " +
           "Last event of each type: ${lastEvents.values.joinToString().ifEmpty { "none" }}. " +
           "Last queue event of each type: ${lastQueueEvents.values.joinToString().ifEmpty { "none" }}"
  }

  private fun consumed(kind: String, id: Int): String =
    "An IDE event dispatcher consumed the $kind. The point is over ${describe(queued[id])}"

  private fun record(event: MouseEvent): String = "${event.`when`} ${event.paramString()} on ${describe(event.component)}"

  private fun describe(component: Component?): String {
    if (component == null) return "none"
    val name = when (component) {
      is AbstractButton -> component.text
      is Dialog -> component.title
      is Frame -> component.title
      else -> component.name
    }
    return "${component.javaClass.name}@${System.identityHashCode(component).toString(16)}" +
           (name?.let { "[$it]" } ?: "")
  }
}
