// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.impl.isProjectViewSplit
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ComponentUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.JTree

/**
 * Finds the tree of the current Project View pane.
 * With the split Project View, it first waits until the tool window has a current pane.
 */
internal suspend fun findProjectViewTree(project: Project): JTree {
  if (isProjectViewSplit()) {
    SplitProjectViewSupport.getInstance().awaitInitialization(project)
  }
  return withContext(Dispatchers.EDT) {
    if (isProjectViewSplit()) {
      findSplitProjectViewTree(project)
    }
    else {
      ProjectView.getInstance(project).currentProjectViewPane?.tree ?: error("The Project View has no current pane")
    }
  }
}

private fun findSplitProjectViewTree(project: Project): JTree {
  val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.PROJECT_VIEW)
                   ?: error("The Project View tool window is not found")
  val component = toolWindow.contentManager.selectedContent?.component ?: error("The Project View tool window has no selected content")
  val trees = ComponentUtil.findComponentsOfType(component, JTree::class.java)
  return trees.singleOrNull() ?: error("The selected content of the Project View has ${trees.size} trees instead of one")
}
