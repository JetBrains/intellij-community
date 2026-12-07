// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.playback.PlaybackContext
import com.intellij.openapi.ui.playback.commands.PlaybackCommandCoroutineAdapter
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Collapses all nodes of the current Project View pane.
 * The IDE saves this state, so the next start shows the nodes collapsed.
 * With an empty saved state, the split Project View can expand a single root node at the next start.
 *
 * The command clears the selection first.
 * Otherwise, the ancestors of the selected node stay expanded, as with the Collapse All action.
 *
 * Syntax: %collapseProjectView
 */
class CollapseProjectViewCommand(text: String, line: Int) : PlaybackCommandCoroutineAdapter(text, line) {
  companion object {
    const val PREFIX: String = CMD_PREFIX + "collapseProjectView"
  }

  override suspend fun doExecute(context: PlaybackContext) {
    val tree = findProjectViewTree(context.project)
    withContext(Dispatchers.EDT) {
      tree.clearSelection()
      TreeUtil.collapseAll(tree, true, 0)
    }
  }
}
