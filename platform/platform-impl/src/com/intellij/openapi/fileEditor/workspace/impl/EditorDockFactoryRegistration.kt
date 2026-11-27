// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockManager
import com.intellij.util.asDisposable
import kotlinx.coroutines.CoroutineScope

/**
 * Registers the editor dock factory of [tree] in [dockManager]. The registration ends with [coroutineScope].
 *
 * This seam is temporary and exists only for the transition to the one tree of the workspace.
 * Inline it when the transition ends.
 */
internal fun registerEditorDockFactory(tree: ProjectEditorTree, dockManager: DockManager, coroutineScope: CoroutineScope) {
  val factoryScope = coroutineScope.childScope("DockableEditorContainerFactory")
  dockManager.register(DockableEditorContainerFactory.TYPE, DockableEditorContainerFactory(tree, factoryScope), factoryScope.asDisposable())
}
