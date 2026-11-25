// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.docking.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFrame
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import com.intellij.ui.docking.DragSession
import java.awt.Component
import java.awt.event.MouseEvent
import java.util.function.Predicate

/** The dock manager of a workspace, with the containers of one project. */
internal class ProjectDockManagerView(private val project: Project, private val manager: DockManagerImpl) : DockManager() {
  override fun register(container: DockContainer, parentDisposable: Disposable) {
    manager.register(container, project, parentDisposable)
  }

  override fun register(id: String, factory: DockContainerFactory, parentDisposable: Disposable) {
    manager.register(id, factory, parentDisposable)
  }

  override fun createDragSession(mouseEvent: MouseEvent, content: DockableContent<*>): DragSession {
    return manager.createDragSession(mouseEvent, content)
  }

  override fun getContainers(): Set<DockContainer> = manager.containersOf(project)

  override fun getIdeFrame(container: DockContainer): IdeFrame? = manager.getIdeFrame(container)

  override fun getDimensionKeyForFocus(key: String): String = manager.getDimensionKeyForFocus(key)

  override fun getContainerFor(c: Component?, filter: Predicate<in DockContainer>): DockContainer? {
    return manager.getContainerFor(project, c, filter)
  }
}
