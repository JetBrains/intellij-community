// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.util.coroutines.childScope
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.toolWindow.ToolWindowHeader
import com.intellij.ui.ClientProperty
import com.intellij.ui.mac.MacTitleBarContent
import com.intellij.ui.mac.MacTitleBarGeometry
import com.intellij.ui.mac.MacWindowTitleBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyListener
import javax.swing.SwingUtilities
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import kotlin.math.max

/**
 * Shows the header of [decorator] in the title bar row of macOS of [window], a tool window in the Window or the Float mode.
 * The header goes there while it is visible and the tool window is not split.
 * Otherwise, the window shows the system title bar row. Call it after the window shows.
 * The disposal of [parentDisposable] gives the header its own border again.
 */
internal fun mergeToolWindowHeaderIntoMacTitleBar(
  window: Window,
  decorator: InternalDecoratorImpl,
  project: Project,
  parentDisposable: Disposable,
) {
  val titleBar = MacWindowTitleBar.of(window) ?: return
  if (titleBar.canMerge) {
    ToolWindowHeaderInMacTitleBar(decorator = decorator, titleBar = titleBar, project = project, parentDisposable = parentDisposable)
  }
}

/**
 * Returns the content of the title bar row for [decorator], or null when the window keeps the system title bar row.
 */
internal fun toolWindowTitleBarContent(decorator: InternalDecoratorImpl): MacTitleBarContent? {
  val header = decorator.header
  if (decorator.mode != InternalDecoratorImpl.Mode.SINGLE || !header.isVisible) {
    return null
  }

  return object : MacTitleBarContent {
    override val height: Int
      get() = SwingUtilities.convertPoint(header, 0, header.height, layeredPaneOf(header)).y

    override fun isTitleBarArea(component: Component): Boolean = header.isTitleBarArea(component)
  }
}

private fun layeredPaneOf(component: Component): Component? = SwingUtilities.getRootPane(component)?.layeredPane

private class ToolWindowHeaderInMacTitleBar(
  private val decorator: InternalDecoratorImpl,
  private val titleBar: MacWindowTitleBar,
  project: Project,
  parentDisposable: Disposable,
) {
  private val header = decorator.header
  private val systemBorder: Border? = header.border
  private var applied: MacTitleBarGeometry? = null

  init {
    val componentListener = object : ComponentAdapter() {
      override fun componentResized(e: ComponentEvent) = update()
      override fun componentMoved(e: ComponentEvent) = update()
      override fun componentShown(e: ComponentEvent) = update()
      override fun componentHidden(e: ComponentEvent) = update()
    }
    header.addComponentListener(componentListener)
    val hierarchyListener = HierarchyListener { update() }
    header.addHierarchyListener(hierarchyListener)

    val coroutineScope = project.service<CoreUiCoroutineScopeHolder>().coroutineScope.childScope("Tool window header in the title bar")
    coroutineScope.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
      titleBar.merged.collect(::apply)
    }

    Disposer.register(parentDisposable) {
      coroutineScope.cancel()
      header.removeComponentListener(componentListener)
      header.removeHierarchyListener(hierarchyListener)
      // the tool window reuses the decorator when it leaves the window or the float mode
      apply(null)
    }
    update()
  }

  private fun update() {
    titleBar.merge(toolWindowTitleBarContent(decorator))
    apply(titleBar.merged.value)
  }

  private fun apply(geometry: MacTitleBarGeometry?) {
    if (geometry == applied) {
      return
    }

    applied = geometry
    if (geometry == null) {
      ClientProperty.put(header, ToolWindowHeader.IN_MAC_TITLE_BAR, null)
      header.border = systemBorder
    }
    else {
      ClientProperty.put(header, ToolWindowHeader.IN_MAC_TITLE_BAR, true)
      // in the Islands theme, the header starts after the gap of its island
      val headerX = layeredPaneOf(header)?.let { SwingUtilities.convertPoint(header, 0, 0, it).x } ?: 0
      @Suppress("UseDPIAwareBorders")
      header.border = EmptyBorder(0, max(0, geometry.leadingInset - headerX), 0, 0)
    }
    header.revalidate()
    header.repaint()
  }
}
