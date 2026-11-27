// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.fileEditor.workspace.impl.ProjectEditorTree
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockableContent
import kotlinx.coroutines.CoroutineScope
import org.jdom.Element
import org.jetbrains.annotations.NonNls

/**
 * Builds the detached trees of the workspace as parts of the one tree. A restored window gives each tab its project by
 * the member key of its entry, and a tab of a member that is not open stays a pending tab of its window.
 */
internal class DockableEditorContainerFactory(private val tree: ProjectEditorTree,
                                              private val coroutineScope: CoroutineScope) : DockContainerFactory.Persistent {
  companion object {
    const val TYPE: @NonNls String = "file-editors"
  }

  override fun createContainer(content: DockableContent<*>?): DockContainer {
    return createEditorDockContainer(
      tree = tree,
      loadingState = false,
      coroutineScope = coroutineScope.childScope(),
      isSingletonEditorInWindow = content is DockableEditor && content.isSingletonEditorInWindow,
    )
  }

  override fun loadContainerFrom(element: Element): DockContainer {
    val container = createEditorDockContainer(
      tree = tree,
      loadingState = true,
      coroutineScope = coroutineScope.childScope(),
      isSingletonEditorInWindow = false,
    )
    container.splitters.readExternal(element.getChild("state"))
    return container
  }
}

internal fun createEditorDockContainer(
  tree: ProjectEditorTree,
  loadingState: Boolean,
  coroutineScope: CoroutineScope,
  isSingletonEditorInWindow: Boolean,
): DockableEditorTabbedContainer {
  var container: DockableEditorTabbedContainer? = null
  val splitters = object : EditorsSplitters(
    tree = tree,
    isMainTree = false,
    coroutineScope = coroutineScope,
  ) {
    override val isSingletonEditorInWindow: Boolean
      get() = isSingletonEditorInWindow

    override fun afterFileClosed(file: VirtualFile) {
      super.afterFileClosed(file)
      container!!.fireContentClosed(file)
    }

    override fun afterFileOpen(file: VirtualFile) {
      super.afterFileOpen(file)
      if (!loadingState) {
        enableRichEmptyStateComponents()
      }
      container!!.fireContentOpen(file)
    }

    override val isFloating: Boolean
      get() = true
  }
  if (!loadingState) {
    splitters.createCurrentWindow()
  }
  container = DockableEditorTabbedContainer(splitters = splitters, disposeWhenEmpty = true, coroutineScope = coroutineScope)
  return container
}