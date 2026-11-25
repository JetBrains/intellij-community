// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.impl.DockManagerImpl
import kotlinx.coroutines.CoroutineScope

// FIXME[khb]: per-project workaround, will be removed
//  Each project manager registers a dock factory of its own in the dock manager of its project.
//  The future form: the tree registers one `DockableEditorContainerFactory(tree, scope)` in the dock manager of the host project, and this
//  file goes.
/**
 * Registers the factory of the editor dock containers.
 *
 * This seam is temporary and exists only for the transition to the one tree of the workspace.
 * Inline it when the transition ends.
 */
internal fun registerEditorDockFactory(
  manager: FileEditorManagerImpl,
  coroutineScope: CoroutineScope,
  parentDisposable: Disposable,
): DockableEditorContainerFactory {
  val factory = DockableEditorContainerFactory(fileEditorManager = manager, coroutineScope = coroutineScope)
  when (val dockManager = DockManager.getInstance(manager.project)) {
    is DockManagerImpl -> dockManager.registerEditorFactory(manager.project, factory, parentDisposable)
    else -> dockManager.register(DockableEditorContainerFactory.TYPE, factory, parentDisposable)
  }
  return factory
}
