// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.workspace.workspaceOrNull
import kotlinx.coroutines.CoroutineScope

// FIXME[khb]: per-project workaround, will be removed
//  The future form: the tree creates `EditorsSplitters(tree = this, isMainTree = true, coroutineScope)`, and this file goes.
/**
 * Creates the splitters of a manager.
 *
 * This seam is temporary and exists only for the transition to the one tree of the workspace.
 * Inline it when the transition ends.
 */
internal fun createEditorsSplitters(manager: FileEditorManagerImpl, coroutineScope: CoroutineScope): EditorsSplitters {
  return EditorsSplitters(
    workspaceManager = workspaceFileEditorManagerOf(manager),
    treeOwner = manager,
    isMainTree = true,
    coroutineScope = coroutineScope,
  )
}

// FIXME[khb]: per-project workaround, will be removed
//  The splitters get the workspace manager through the project manager that owns their tree, and it can be `null`.
//  The future form: `tree.workspaceManager`, never `null`.
/**
 * The workspace manager of the workspace of [manager]. `null` where the project has no workspace.
 * It does not ask for the service `FileEditorManager`, because its constructor can run at the call.
 */
internal fun workspaceFileEditorManagerOf(manager: FileEditorManagerImpl): WorkspaceFileEditorManagerImpl? {
  val workspace = manager.project.workspaceOrNull ?: return null
  return WorkspaceFileEditorManager.getInstance(workspace) as? WorkspaceFileEditorManagerImpl
}
