// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("JAVA_MODULE_DOES_NOT_EXPORT_PACKAGE")
package com.intellij.platform.impl.toolkit

import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.MouseEvent
import java.awt.peer.MouseInfoPeer
import java.lang.ref.WeakReference
import javax.swing.SwingUtilities

object IdeMouseInfoPeer: MouseInfoPeer {
  private val lastMouseCoords = Point()
  private var lastWindowUnderMouse: WeakReference<Window>? = null
  private var lastComponentUnderCursor: WeakReference<Component>? = null

  override fun fillPointWithCoords(point: Point): Int {
    point.location = lastMouseCoords
    val screenDevices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
    return screenDevices.indices.minByOrNull {
      screenDevices[it].defaultConfiguration.bounds.squaredDistanceTo(point)
    } ?: 0
  }

  private fun Rectangle.squaredDistanceTo(point: Point): Int {
    val dx = point.x.coerceIn(bounds.x, bounds.x + bounds.width) - point.x
    val dy = point.y.coerceIn(bounds.y, bounds.y + bounds.height) - point.y
    return dx * dx + dy * dy
  }

  override fun isWindowUnderMouse(w: Window): Boolean {
    return w == lastWindowUnderMouse?.get()
  }

  fun getComponentUnderCursor(): Component? = lastComponentUnderCursor?.get()

  fun processMouseEvent(event: MouseEvent, window: Window) {
    lastMouseCoords.setLocation(event.xOnScreen, event.yOnScreen)
    lastWindowUnderMouse = WeakReference(window)
    val component = SwingUtilities.getDeepestComponentAt(window, event.x, event.y)
    if (component == null || event.id == MouseEvent.MOUSE_EXITED && component === window) {
      lastComponentUnderCursor = null
    }
    else {
      lastComponentUnderCursor = WeakReference(component)
    }
  }
}