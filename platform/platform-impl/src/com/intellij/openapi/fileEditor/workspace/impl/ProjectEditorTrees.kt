// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.workspace
import org.jetbrains.annotations.ApiStatus

/**
 * The tree of [project] in its workspace manager.
 * `null`: the file editor manager of [project] is not a `FileEditorManagerImpl`, as in a light test.
 */
internal fun projectEditorTree(project: Project): ProjectEditorTree? {
  FileEditorManager.getInstance(project) as? FileEditorManagerImpl ?: return null
  return (project.workspace.service<WorkspaceFileEditorManager>() as WorkspaceFileEditorManagerImpl).tree
}

/** The tree of [project] in its workspace manager, when the project has a file editor manager. */
internal suspend fun projectEditorTreeAsync(project: Project): ProjectEditorTree? {
  FileEditorManager.getInstanceAsync(project) as? FileEditorManagerImpl ?: return null
  return (project.workspace.serviceAsync<WorkspaceFileEditorManager>() as WorkspaceFileEditorManagerImpl).tree
}

/**
 * The main splitters of the tree of [project]. A caller that needs one project uses it until the trees join.
 *
 * @throws IllegalStateException when [project] has no tree
 */
@ApiStatus.Internal
fun projectEditorSplitters(project: Project): EditorsSplitters {
  val tree = projectEditorTree(project) ?: error("No editor tree for $project")
  return tree.mainSplitters
}

/**
 * `true` when a window of the tree of [project] keeps a pending tab of a closed member.
 * `false` also when [project] has no tree.
 */
@ApiStatus.Internal
fun projectEditorTreeHasPendingTabs(project: Project): Boolean {
  val tree = projectEditorTree(project) ?: return false
  return tree.getAllSplitters().any { splitters -> splitters.windows().any { it.pendingTabs.isNotEmpty() } }
}
