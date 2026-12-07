// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.ide.projectView.impl.AbstractProjectViewPane
import com.intellij.ide.projectView.impl.isProjectViewSplit
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.playback.PlaybackContext
import com.intellij.openapi.ui.playback.commands.PlaybackCommandCoroutineAdapter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.tree.TreeChildrenLoadWatcher
import com.intellij.util.ui.tree.TreeUtil
import com.jetbrains.performancePlugin.PerformanceTestSpan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.concurrency.await
import javax.swing.JTree
import javax.swing.tree.TreePath
import kotlin.time.Duration.Companion.minutes

/**
 * Expands a directory in the current Project View pane and measures the time until its real children appear.
 *
 * First, the command makes the directory visible and selected, but collapsed.
 * Then it expands the directory at once, so the preloading of the children can still run.
 * The span [SPAN_NAME] starts right before the expansion.
 * It ends one EDT event after the real children arrive, see [TreeChildrenLoadWatcher].
 * The span attribute `childCount` holds the count of the real children.
 *
 * The ancestors of the directory should be collapsed when the command starts, see [CollapseProjectViewCommand].
 *
 * Syntax: %expandProjectViewDirectory <path relative to the project directory>
 */
class ExpandProjectViewDirectoryCommand(text: String, line: Int) : PlaybackCommandCoroutineAdapter(text, line) {
  companion object {
    const val PREFIX: String = CMD_PREFIX + "expandProjectViewDirectory"
    const val SPAN_NAME: String = "expandProjectViewDirectory"
    private val TIMEOUT = 2.minutes
    private val LOG = logger<ExpandProjectViewDirectoryCommand>()
  }

  override suspend fun doExecute(context: PlaybackContext) {
    val project = context.project
    val relativePath = extractCommandArgument(PREFIX)
    val directory = findDirectory(project, relativePath)
    val tree = findProjectViewTree(project)
    withContext(Dispatchers.EDT) {
      val path = withTimeout(TIMEOUT) {
        if (isProjectViewSplit()) showInSplitProjectView(project, tree, directory) else showInProjectView(tree, directory)
      }
      check(tree.isCollapsed(path)) { "The directory $relativePath is expanded already" }
      LOG.info("Expanding $path, the tree has ${tree.rowCount} visible rows")
      measureExpansion(tree, path, relativePath)
    }
  }

  private suspend fun findDirectory(project: Project, relativePath: String): VirtualFile {
    val directory = if (isProjectViewSplit()) {
      SplitProjectViewSupport.getInstance().findFile(project, relativePath)
    }
    else {
      OpenFileCommand.findFile(relativePath, project)
    }
    return directory ?: error("File $relativePath not found")
  }

  private suspend fun showInProjectView(tree: JTree, directory: VirtualFile): TreePath {
    // The visitor expands only the ancestors of the directory. Select In would expand the directory too.
    return TreeUtil.promiseSelect(tree, AbstractProjectViewPane.createVisitor(directory)).await()
  }

  private suspend fun showInSplitProjectView(project: Project, tree: JTree, directory: VirtualFile): TreePath {
    val support = SplitProjectViewSupport.getInstance()
    support.selectIn(project, directory)
    // Select In ends with no error after its internal timeouts, so make sure that it selected the directory.
    val path = tree.selectionPath ?: error("Select In of ${directory.name} selected nothing")
    check(support.isDirectoryNode(path.lastPathComponent, directory.name)) { "Select In of ${directory.name} selected $path instead" }
    return path
  }

  private suspend fun measureExpansion(tree: JTree, path: TreePath, relativePath: String) {
    val loadedChildCount = CompletableDeferred<Int>()
    val watcher = TreeChildrenLoadWatcher(tree.model, path, object : TreeChildrenLoadWatcher.Listener {
      override fun childrenLoaded(childCount: Int) {
        loadedChildCount.complete(childCount)
      }

      override fun nodeRemoved() {
        loadedChildCount.completeExceptionally(IllegalStateException("The node of $relativePath left the tree"))
      }
    })
    val span = PerformanceTestSpan.TRACER.spanBuilder(SPAN_NAME).setParent(PerformanceTestSpan.getContext()).startSpan()
    try {
      tree.expandPath(path)
      watcher.start()
      val childCount = withTimeout(TIMEOUT) { loadedChildCount.await() }
      yield() // the tree handles the events that are in the queue with the children
      span.setAttribute("childCount", childCount.toLong())
    }
    finally {
      watcher.stop()
      span.end()
    }
  }
}
