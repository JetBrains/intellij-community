// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.jetbrains.performancePlugin.remotedriver.robot

import com.intellij.ide.IdeEventQueue
import com.intellij.ide.dnd.DnDAware
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ModalityStateListener
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.UIUtil
import com.jetbrains.performancePlugin.remotedriver.waitFor
import org.assertj.swing.awt.AWT.isPointInScreenBoundaries
import org.assertj.swing.awt.AWT.translate
import org.assertj.swing.awt.AWT.visibleCenterOf
import org.assertj.swing.core.MouseButton
import org.assertj.swing.core.Robot
import org.assertj.swing.core.Scrolling.scrollToVisible
import org.assertj.swing.exception.ActionFailedException.actionFailure
import org.assertj.swing.timing.Pause.pause
import java.awt.AWTEvent
import java.awt.Component
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.time.Duration
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.math.ln
import kotlin.time.Duration.Companion.seconds

internal class SmoothRobot(
  basicRobot: Robot,
  awtRobot: java.awt.Robot,
) : AbstractIdeRobot(basicRobot, awtRobot) {

  init {
    settings().apply {
      delayBetweenEvents(10)
      simpleWaitForIdle(true)
      timeoutToFindPopup(1000)
    }
    Toolkit.getDefaultToolkit().addAWTEventListener(KeyLoggerAWTEventListener, AWTEvent.KEY_EVENT_MASK)
  }

  override fun doubleKey(keyCode: Int) {
    awtRobot.keyPress(keyCode)
    awtRobot.keyRelease(keyCode)
    Thread.sleep(10)
    awtRobot.keyPress(keyCode)
    awtRobot.keyRelease(keyCode)
  }

  override fun doublePressKeyAndHold(key: Int) {
    awtRobot.keyPress(key)
    awtRobot.keyRelease(key)
    Thread.sleep(10)
    awtRobot.keyPress(key)
  }

  override fun moveMouse(component: Component) {
    if (component is JComponent) {
      scrollToVisible(this, component)
    }
    val where = visibleCenterOf(component)
    moveMouse(component, where)
  }

  override fun moveMouse(component: Component, point: Point) {
    val translatedPoint = performOnEdt { translate(component, point.x, point.y) }
    checkNotNull(translatedPoint) { "Translated point should be not null" }
    moveMouse(translatedPoint.x, translatedPoint.y)
  }

  //smooth mouse move to component
  override fun moveMouse(c: Component, x: Int, y: Int) {
    moveMouseWithAttempts(c, x, y)
  }

  override fun moveMouse(point: Point) {
    moveMouse(point.x, point.y)
  }

  override fun moveMouse(x: Int, y: Int) {
    smoothMoveMouse(x, y)
  }

  override fun click(where: Point, button: MouseButton, times: Int) {
    moveMouseAndClick(where, button, times)
  }

  override fun pressMouse(component: Component, point: Point) {
    moveMouse(component, point)
    basicRobot.pressMouse(component, point)
  }

  override fun pressMouse(component: Component, point: Point, mouseButton: MouseButton) {
    moveMouse(component, point)
    basicRobot.pressMouse(component, point, mouseButton)
  }

  override fun pressMouse(point: Point, mouseButton: MouseButton) {
    moveMouse(point)
    basicRobot.pressMouse(point, mouseButton)
  }

  override fun dragAndDrop(fromComponent: Component, fromPoint: Point, toComponent: Component, toPoint: Point) {
    moveMouse(fromComponent, fromPoint)
    try {
      pause(300)
      basicRobot.pressMouse(fromComponent, fromPoint, MouseButton.LEFT_BUTTON)
      pause(500)
      moveMouse(toComponent, toPoint)
      pause(500)
    }
    finally {
      basicRobot.releaseMouse(MouseButton.LEFT_BUTTON)
    }
  }

  override fun cleanUp() {
    Toolkit.getDefaultToolkit().removeAWTEventListener(KeyLoggerAWTEventListener)
  }

  private fun smoothMoveMouse(x: Int, y: Int) {
    val pauseConstMs = settings().delayBetweenEvents().toLong()
    val n = 20
    val start = MouseInfo.getPointerInfo().location
    val dx = (x - start.x) / n.toDouble()
    val dy = (y - start.y) / n.toDouble()
    for (step in 1..n) {
      basicRobot.moveMouse(
        (start.x + dx * ((ln(1.0 * step / n) - ln(1.0 / n)) * n / (0 - ln(1.0 / n)))).toInt(),
        (start.y + dy * ((ln(1.0 * step / n) - ln(1.0 / n)) * n / (0 - ln(1.0 / n)))).toInt()
      )
      pause(pauseConstMs)
    }
    basicRobot.moveMouse(x, y)
  }

  override fun doClick(component: Component, where: Point?, mouseButton: MouseButton, clickCount: Int) {
    val observation = clickAndObserve(component, where, mouseButton, clickCount, strict = false)
    observation.verify(System.getProperty("driver.robot.fail.on.unconfirmed.click") != "false", logger::warn)
    observation.modalConfirmation?.let { logger.info(it) }
  }

  override fun strictClick(component: Component, point: Point?) {
    if (performOnEdt { component.mouseListeners.isEmpty() } == true) {
      doClick(component, point, MouseButton.LEFT_BUTTON, 1)
      return
    }

    for (attempt in 1..STRICT_CLICK_ATTEMPTS) {
      val observation = clickAndObserve(component, point, MouseButton.LEFT_BUTTON, 1, strict = true)
      if (observation.delivered) return
      logger.warn("Strict click attempt $attempt of $STRICT_CLICK_ATTEMPTS. ${observation.diagnostics()}")
    }
  }

  private fun clickAndObserve(component: Component, where: Point?, button: MouseButton, count: Int, strict: Boolean): ClickObservation {
    if (where == null) moveMouse(component) else moveMouse(component, where)
    ApplicationManager.getApplication().invokeAndWait({}, ModalityState.any())

    if (where == null && component is JComponent) scrollToVisible(basicRobot, component)
    val point = where ?: visibleCenterOf(component)
    val observation = performOnEdt {
      val screenPoint = checkNotNull(translate(component, point.x, point.y)) { "Cannot locate $component on screen" }
      ClickObservation(component, screenPoint, button.awtButton, count, strict, ::componentUnderPoint, ::isOverDnDSelection)
    }!!
    if (!isPointInScreenBoundaries(observation.screenPoint)) {
      throw actionFailure("The component to click is out of the boundaries of the screen")
    }
    val toolkit = Toolkit.getDefaultToolkit()
    val queueObservation = Disposer.newDisposable("click observation")
    toolkit.addAWTEventListener(observation, AWTEvent.MOUSE_EVENT_MASK)
    try {
      @Suppress("DEPRECATION")
      IdeEventQueue.getInstance()
        .addPreprocessor(IdeEventQueue.EventDispatcher { observation.queueDispatchStarted(it); false }, queueObservation)
      @Suppress("DEPRECATION")
      IdeEventQueue.getInstance()
        .addPostprocessor(IdeEventQueue.EventDispatcher { observation.queueDispatchFinished(it); false }, queueObservation)
      ApplicationManager.getApplication().messageBus.connect(queueObservation).subscribe(ModalityStateListener.TOPIC, observation)
      basicRobot.click(observation.screenPoint, button, count)
      observation.awaitDelivery(CLICK_DELIVERY_TIMEOUT)
      if (!observation.delivered) performOnEdt { observation.confirmIfTargetGone() }
    }
    finally {
      Disposer.dispose(queueObservation)
      toolkit.removeAWTEventListener(observation)
    }
    return observation
  }

  override fun doPressAndReleaseKey(keyCode: Int, modifiers: Int) {
    basicRobot.pressAndReleaseKey(keyCode, modifiers)
  }

  private fun componentUnderPoint(event: MouseEvent): Component? =
    event.component?.let { UIUtil.getDeepestComponentAt(it, event.x, event.y) }

  private fun isOverDnDSelection(event: MouseEvent): Boolean {
    val component = componentUnderPoint(event)
    return component is DnDAware && component.isOverSelection(SwingUtilities.convertPoint(event.component, event.point, component))
  }

  private fun moveMouseAndClick(where: Point, button: MouseButton, times: Int) {
    moveMouse(where.x, where.y)
    basicRobot.click(where, button, times)
  }

  private fun moveMouseWithAttempts(c: Component, x: Int, y: Int, attempts: Int = 3) {
    waitFor(Duration.ofSeconds(5), Duration.ofSeconds(1)) { performOnEdt { c.isShowing }!! }

    val componentLocation: Point = checkNotNull(performOnEdt { translate(c, x, y) })
    moveMouse(componentLocation.x, componentLocation.y)

    val componentLocationAfterMove: Point = checkNotNull(performOnEdt { translate(c, x, y) })
    val mouseLocation = MouseInfo.getPointerInfo().location
    if (mouseLocation.x != componentLocationAfterMove.x || mouseLocation.y != componentLocationAfterMove.y)
      moveMouseWithAttempts(c, x, y, attempts - 1)
  }

  private object KeyLoggerAWTEventListener : AWTEventListener {
    override fun eventDispatched(event: AWTEvent) {
      if (event !is KeyEvent) return
      when (event.id) {
        KeyEvent.KEY_PRESSED -> logger.info("KEY_PRESSED: ${KeyEvent.getKeyText(event.keyCode)} on ${event.component}")
        KeyEvent.KEY_RELEASED -> logger.info("KEY_RELEASED: ${KeyEvent.getKeyText(event.keyCode)} on ${event.component}")
      }
    }
  }

  companion object {
    private val logger = logger<SmoothRobot>()
    private val CLICK_DELIVERY_TIMEOUT = 3.seconds
    private const val STRICT_CLICK_ATTEMPTS = 3
  }
}
