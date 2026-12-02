package com.intellij.driver.sdk.ui

import com.intellij.driver.sdk.ui.components.UiComponent
import java.awt.Point
import java.awt.event.KeyEvent

fun UiRobot.pasteText(text: String) {
  driver.copyToClipboard(text)

  keyboard {
    hotKeyWithDefaultModifierKey(KeyEvent.VK_V)
  }
}

fun UiRobot.dragAndDrop(from: UiComponent, fromPoint: Point? = null, to: UiComponent, toPoint: Point? = null) {
  robot.dragAndDrop(
    from.component,
    fromPoint ?: from.component.let { Point(it.width / 2, it.height / 2) },
    to.component,
    toPoint ?: to.component.let { Point(it.width / 2, it.height / 2) }
  )
}

fun UiComponent.dragAndDrop(to: UiComponent, toPoint: Point? = null) {
  driver.ui.dragAndDrop(this, to = to, toPoint = toPoint)
}
