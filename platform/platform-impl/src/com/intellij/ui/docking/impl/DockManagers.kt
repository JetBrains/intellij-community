// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ui.docking.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import org.jetbrains.annotations.ApiStatus

/** The dock manager of the workspace of [project], with the containers of [project]. */
@ApiStatus.Internal
fun dockManagerIfCreated(project: Project): DockManager? {
  val manager = project.workspaceOrNull?.serviceIfCreated<DockManager>() as? DockManagerImpl
  return manager?.let { ProjectDockManagerView(project, it) }
}

/** Registers [container] of [project] in the dock manager of its workspace. The containers of another member do not include it. */
@ApiStatus.Internal
fun registerDockContainer(project: Project, container: DockContainer, parentDisposable: Disposable) {
  when (val manager = DockManager.getInstanceOrNull(project)) {
    is DockManagerImpl -> manager.register(container, project, parentDisposable)
    null -> Unit
    else -> manager.register(container, parentDisposable)
  }
}

/** `true` when [content] is an editor tab of a project that is not [project]. */
@ApiStatus.Internal
fun isDockContentOfOtherProject(content: DockableContent<*>, project: Project): Boolean {
  val contentProject = (content as? DockableEditor)?.project ?: return false
  return contentProject !== project
}

/** The main editor container of [project], then its detached editor containers. */
@ApiStatus.Internal
fun editorDockContainersOf(project: Project): List<DockContainer> {
  val mainEditor = (project.serviceIfCreated<FileEditorManager>() as? FileEditorManagerEx)?.dockContainer ?: return emptyList()
  val separateWindows = dockManagerIfCreated(project)?.containers.orEmpty().filter { it is DockableEditorTabbedContainer && it !== mainEditor }
  return listOf(mainEditor) + separateWindows
}
