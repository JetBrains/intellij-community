// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.fus

import com.intellij.ide.actions.ToolWindowTabLocation
import com.intellij.ide.actions.ToolWindowTabLocationFusUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Component
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

/**
 * Gives the [ToolWindowTabLocation] of the terminal [component] for the FUS events.
 *
 * A tool window keeps only the component of the selected tab in the component hierarchy.
 * So [ToolWindowTabLocationFusUtil.fromComponentHierarchy] gives `null` for a tab that is not selected.
 * A shell can start a command after the user selects another tab, for example a command that the user typed ahead.
 * Then [currentLocation] gives the last location that the hierarchy of [component] had.
 */
@ApiStatus.Internal
class TerminalTabLocationTracker @VisibleForTesting constructor(
  private val component: Component,
  parentDisposable: Disposable,
  private val locate: (Component) -> ToolWindowTabLocation?,
) {
  constructor(component: Component, parentDisposable: Disposable) :
    this(component, parentDisposable, ToolWindowTabLocationFusUtil::fromComponentHierarchy)

  private var lastLocation: ToolWindowTabLocation? = null

  init {
    val listener = HierarchyListener { event ->
      if (event.changeFlags and HierarchyEvent.PARENT_CHANGED.toLong() != 0L) {
        currentLocation()
      }
    }
    component.addHierarchyListener(listener)
    Disposer.register(parentDisposable) { component.removeHierarchyListener(listener) }
  }

  /**
   * The location of [component] in the hierarchy now, or the last known location when [component] is out of a tool window and an editor.
   * `null` when [component] was never in a tool window or an editor.
   */
  @RequiresEdt
  fun currentLocation(): ToolWindowTabLocation? {
    val location = locate(component)
    if (location != null) {
      lastLocation = location
    }
    return location ?: lastLocation
  }
}
