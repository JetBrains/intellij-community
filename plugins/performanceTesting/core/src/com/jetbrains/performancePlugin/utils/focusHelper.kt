// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.utils

import com.intellij.codeInsight.daemon.impl.EditorTracker
import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TypingTarget
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.UIUtil
import com.jetbrains.performancePlugin.commands.takeScreenshotOfAllWindows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.Window
import javax.swing.SwingUtilities

class FocusHelper

@RequiresEdt
internal fun focusedTypingTarget(): TypingTarget? {
  var each: Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
  while (each != null) {
    if (each is TypingTarget) {
      return each
    }
    each = each.parent
  }
  return null
}

/**
 * Activates the project window before typing, unless keyboard focus is already in a typing target
 * of the project frame or of a window owned by it (e.g. a non-modal dialog such as Evaluate Expression).
 */
suspend fun focusProjectWindowForTyping(project: Project) {
  withContext(Dispatchers.EDT) {
    val target = focusedTypingTarget() as? Component
    val frame = WindowManager.getInstance().getFrame(project)
    if (target != null && frame != null) {
      var window: Window? = SwingUtilities.getWindowAncestor(target)
      while (window != null) {
        if (window === frame) {
          return@withContext
        }
        window = window.owner
      }
    }
    ProjectUtil.focusProjectWindow(project, true)
  }
}

suspend fun findTypingTarget(project: Project): TypingTarget? = withContext<TypingTarget?>(Dispatchers.EDT) {
    focusedTypingTarget()?.let { return@withContext it }
    val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner

    val editorTracker = EditorTracker.getInstance(project)
    val message = "There is no focus in editor (focusOwner=${
      focusOwner?.let {
        UIUtil.uiParents(it, false).joinToString(separator = "\n  ->\n")
      }
    },\neditorTracker=$editorTracker)"

    takeScreenshotOfAllWindows("no-focus-in-editor")

    val activeEditors = editorTracker.activeEditors
    activeEditors.firstOrNull()?.let {
      it.contentComponent.requestFocusInWindow()
      logger<FocusHelper>().warn(message)
      return@withContext null
    }
    throw IllegalStateException(message)
  }