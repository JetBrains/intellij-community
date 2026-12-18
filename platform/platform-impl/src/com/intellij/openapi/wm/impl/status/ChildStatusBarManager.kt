// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status

import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.EDT
import kotlinx.collections.immutable.persistentHashSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job

/**
 * Manages child status bars for detached windows.
 * Handles creation, widget propagation, and lifecycle of child status bars.
 */
internal class ChildStatusBarManager(
  private val parent: IdeStatusBarImpl,
  private val widgetRegistry: WidgetRegistry,
) {
  @Volatile
  private var children = persistentHashSetOf<IdeStatusBarImpl>()
  private val coroutineEntries = LinkedHashSet<CoroutineWidgetEntry>()

  val size: Int
    get() = children.size

  fun isEmpty(): Boolean = children.isEmpty()

  @RequiresEdt
  fun createChild(coroutineScope: CoroutineScope, currentFileEditorFlow: StateFlow<FileEditor?>): IdeStatusBarImpl {
    EDT.assertIsEdt()
    val bar = IdeStatusBarImpl(
      parentCs = coroutineScope,
      getProject = parent::project,
      addToolWindowWidget = false,
      currentFileEditorFlow = currentFileEditorFlow,
    )
    bar.isVisible = parent.isVisible

    synchronized(parent) {
      children = children.adding(bar)
    }
    coroutineScope.coroutineContext.job.invokeOnCompletion {
      synchronized(parent) {
        children = children.removing(bar)
      }
    }

    // Propagate ALL existing widgets to the new child
    for (bean in widgetRegistry.getAllBeans()) {
      if (!bean.isCoroutineMounted) {
        propagateWidgetToChild(widget = bean.widget, position = bean.position, anchor = bean.order, child = bar, sort = false)
      }
    }
    for (entry in coroutineEntries.toList()) {
      entry.mountOnChild(child = bar, sort = false)
    }
    bar.sortWidgets(Position.LEFT)
    bar.sortWidgets(Position.RIGHT)

    return bar
  }

  @RequiresEdt
  fun registerCoroutineWidget(entry: CoroutineWidgetEntry) {
    coroutineEntries.add(entry)
  }

  @RequiresEdt
  fun unregisterCoroutineWidget(entry: CoroutineWidgetEntry) {
    coroutineEntries.remove(entry)
  }

  @RequiresEdt
  fun mountCoroutineWidgetOnChildren(entry: CoroutineWidgetEntry) {
    for (child in children) {
      entry.mountOnChild(child = child, sort = true)
    }
  }

  @RequiresEdt
  fun updateCoroutineWidgetOrders(orders: Map<String, LoadingOrder>) {
    for (entry in coroutineEntries) {
      orders[entry.id]?.let { entry.order = it }
    }
  }

  fun propagateWidgetToChild(
    widget: StatusBarWidget,
    position: Position,
    anchor: LoadingOrder,
    child: IdeStatusBarImpl,
    sort: Boolean = true,
  ) {
    val childWidget: StatusBarWidget = when (widget) {
      is ChildStatusBarWidget -> widget.createForChild(child)
      is StatusBarWidget.Multiframe -> widget.copy()
      else -> return
    }

    val component = wrap(childWidget)
    if (component is StatusBarWidgetWrapper) {
      component.beforeUpdate()
    }
    child.addWidgetToSelf(WidgetBean(childWidget, position, component, anchor))
    if (sort) {
      child.sortWidgets(position)
    }
  }

  fun propagateToAll(widget: StatusBarWidget, position: Position, anchor: LoadingOrder) {
    for (child in children) {
      propagateWidgetToChild(widget, position, anchor, child)
    }
  }

  fun updateAll(action: (IdeStatusBarImpl) -> Unit) {
    for (child in children) {
      action(child)
    }
  }

  fun setVisibilityForAll(visible: Boolean) {
    for (child in children) {
      child.isVisible = visible
    }
  }
}
