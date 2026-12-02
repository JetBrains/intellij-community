// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.FrameWrapper
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WindowInfo
import com.intellij.openapi.wm.impl.ToolWindowExternalDecorator.Companion.DECORATOR_PROPERTY
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.ui.ClientProperty
import com.intellij.util.ui.JBInsets
import java.awt.Component
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent

internal class WindowedDecorator(
  private val project: Project,
  @NlsContexts.DialogTitle title: String,
  private val decorator: InternalDecoratorImpl,
) : FrameWrapper(project = project, title = title, component = decorator), ToolWindowExternalDecorator {

  private val boundsHelper = ToolWindowExternalDecoratorBoundsHelper(this)

  override val id = decorator.toolWindowId

  init {
    val frame = getFrame()
    frame.addComponentListener(object : ComponentAdapter() {
      override fun componentMoved(e: ComponentEvent?) {
        if (LOG.isTraceEnabled) {
          LOG.trace(
            "Windowed tool window $id" +
            " moved to ${frame.bounds}," +
            " scheduling bounds update"
          )
        }
        decorator.toolWindow.onMovedOrResized()
      }
      // resize is handled by the internal decorator
    })
    ClientProperty.put(frame, DECORATOR_PROPERTY, this)
  }

  override val window: Window
    get() = getFrame()

  override fun getToolWindowType() = ToolWindowType.WINDOWED

  override fun apply(info: WindowInfo) {
    val bounds = info.floatingBounds
    if (bounds != null) {
      if (LOG.isDebugEnabled) {
        LOG.debug("Applying windowed tool window ${info.id} bounds $bounds")
      }
      getFrame().bounds = bounds
    }
    else {
      if (LOG.isDebugEnabled) {
        LOG.debug("Windowed tool window ${info.id} info has no bounds, not applying anything")
      }
    }
  }

  override fun setLocationRelativeTo(parentFrame: Component?) {
    getFrame().setLocationRelativeTo(parentFrame)
    boundsHelper.bounds = getFrame().bounds
  }

  override var visibleWindowBounds: Rectangle
    get() {
      val result = getFrame().bounds
      JBInsets.removeFrom(result, getFrame().invisibleInsets)
      return result
    }
    set(value) {
      boundsHelper.bounds = value
      val newBounds = Rectangle(value)
      JBInsets.addTo(newBounds, getFrame().invisibleInsets)
      getFrame().bounds = newBounds
    }

  override fun log(): Logger = LOG

  /**
   * Shows the tool window header in the title bar row of macOS. See [mergeToolWindowHeaderIntoMacTitleBar].
   */
  fun mergeHeaderIntoTitleBar() {
    mergeToolWindowHeaderIntoMacTitleBar(window = getFrame(), decorator = decorator, project = project, parentDisposable = this)
  }
}

private val LOG = logger<WindowedDecorator>()
