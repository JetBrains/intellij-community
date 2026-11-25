// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ui.docking.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.project.Project
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import org.jetbrains.annotations.ApiStatus

/** The dock manager of a project, when it exists. */
@ApiStatus.Internal
fun dockManagerIfCreated(project: Project): DockManager? = project.serviceIfCreated<DockManager>()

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
