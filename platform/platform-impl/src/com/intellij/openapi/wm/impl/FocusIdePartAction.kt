// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.headertoolbar.MainToolbar
import com.intellij.openapi.wm.impl.status.IdeStatusBarImpl
import com.intellij.toolWindow.ToolWindowPane
import com.intellij.toolWindow.ToolWindowToolbar
import com.intellij.ui.ClientProperty
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.lang.ref.WeakReference
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.SwingUtilities

private val RESTORE_FOCUS_TARGET: Key<WeakReference<Component>> = Key.create("FocusIdePartAction.restoreFocusTarget")

internal class FocusNextIdePartAction : FocusIdePartAction(next = true)

internal class FocusPreviousIdePartAction : FocusIdePartAction(next = false)

internal abstract class FocusIdePartAction(private val next: Boolean) : DumbAwareAction(), ActionRemoteBehaviorSpecification.Frontend {
  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val rootPane = WindowManager.getInstance().getFrame(project)?.rootPane ?: return
    val parts = findParts(project, rootPane)
    val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    val current = parts.indexOfFirst { focusOwner != null && it.containsFocus(focusOwner) }
    if (current < 0) {
      ClientProperty.put(rootPane, RESTORE_FOCUS_TARGET, focusOwner?.let { WeakReference(it) })
    }

    for (index in partsToTry(parts.size, current, next)) {
      if (parts[index].focusFirstItem()) {
        return
      }
    }
  }

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = e.project != null
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

@VisibleForTesting
internal fun partsToTry(partCount: Int, current: Int, next: Boolean): List<Int> {
  val step = if (next) 1 else -1
  val start = if (current >= 0) current + step else if (next) 0 else partCount - 1
  val count = if (current >= 0) partCount - 1 else partCount
  return List(count) { Math.floorMod(start + it * step, partCount) }
}

private class IdePart(val containsFocus: (focusOwner: Component) -> Boolean, val focusFirstItem: () -> Boolean)

private fun findParts(project: Project, rootPane: JRootPane): List<IdePart> {
  val components = UIUtil.uiTraverser(rootPane).expand { it !is ToolWindowPane }.filter { it.isShowing }.toList()
  val mainToolbar = components.firstNotNullOfOrNull { it as? MainToolbar }
  val statusBar = WindowManager.getInstance().getStatusBar(project) as? IdeStatusBarImpl
  return buildList {
    if (mainToolbar != null) {
      add(IdePart(mainToolbar::isFocusInside, mainToolbar::focusFirstItem))
    }
    for (toolbar in toolWindowToolbarsInFocusOrder(components)) {
      add(IdePart({ SwingUtilities.isDescendingFrom(it, toolbar) }, toolbar::focusFirstItem))
    }
    if (statusBar != null) {
      add(IdePart({ SwingUtilities.isDescendingFrom(it, statusBar) }, statusBar::focusFirstWidget))
    }
  }
}

@VisibleForTesting
internal fun toolWindowToolbarsInFocusOrder(components: List<Component>): List<ToolWindowToolbar> {
  val toolbars = components.filterIsInstance<ToolWindowToolbar>().associateBy { it.anchor }
  return listOfNotNull(
    toolbars[ToolWindowAnchor.TOP],
    toolbars[ToolWindowAnchor.LEFT],
    toolbars[ToolWindowAnchor.RIGHT],
    toolbars[ToolWindowAnchor.BOTTOM],
  )
}

internal fun restoreFocusFromPart(part: JComponent) {
  val project = ProjectUtil.getProjectForComponent(part) ?: return
  val rootPane = part.rootPane
  val savedFocus = ClientProperty.get(rootPane, RESTORE_FOCUS_TARGET)?.get()
  if (rootPane != null) {
    ClientProperty.put(rootPane, RESTORE_FOCUS_TARGET, null)
  }
  if (savedFocus != null && savedFocus.isShowing && savedFocus.isEnabled) {
    IdeFocusManager.getGlobalInstance().requestFocusInProject(savedFocus, project)
    return
  }

  val toolWindowManager = ToolWindowManager.getInstance(project)
  toolWindowManager.activateEditorComponent()
  SwingUtilities.invokeLater {
    if (!toolWindowManager.isEditorComponentActive) {
      KeyboardFocusManager.getCurrentKeyboardFocusManager().clearGlobalFocusOwner()
    }
  }
}
