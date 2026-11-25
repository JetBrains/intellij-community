// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockableContent
import org.jdom.Element

/** The attribute of a saved window `content` that holds the [memberKey] of the project of the window. */
internal const val EDITOR_DOCK_MEMBER_ATTRIBUTE: String = "project"

/**
 * The one editor factory of a workspace. It builds a container with the factory of the right member.
 *
 * Use it on the EDT only.
 */
internal class WorkspaceEditorDockContainerFactory(private val workspace: Workspace) : DockContainerFactory.Persistent {
  private val members = LinkedHashMap<Project, DockableEditorContainerFactory>()

  val isEmpty: Boolean
    get() = members.isEmpty()

  /** Adds the factory of [project]. The last factory of a project wins. */
  fun add(project: Project, factory: DockableEditorContainerFactory) {
    members.put(project, factory)
  }

  /** Removes the factory of [project] only when it is [factory]. */
  fun remove(project: Project, factory: DockableEditorContainerFactory) {
    members.remove(project, factory)
  }

  // a tab with no project goes to the active project of the frame, and the host project owns the frame
  @OptIn(LegacyWorkspaceHostApi::class)
  override fun createContainer(content: DockableContent<*>?): DockContainer {
    val project = (content as? DockableEditor)?.project
    val member = if (project != null) {
      requireNotNull(members.get(project)) { "No editor dock factory for the member ${workspace.memberKey(project)}" }
    }
    else {
      members.get(IdeFrameGuests.activeProjectOf(workspace.hostProject)) ?: members.values.firstOrNull()
    }
    return requireNotNull(member) {
      "No factory for content type=${DockableEditorContainerFactory.TYPE}"
    }.createContainer(content)
  }

  override fun loadContainerFrom(element: Element): DockContainer {
    val key = element.getAttributeValue(EDITOR_DOCK_MEMBER_ATTRIBUTE)
    val member = members.entries.firstOrNull { workspace.memberKey(it.key) == key }?.value
    return requireNotNull(member) {
      "No factory for content type=${DockableEditorContainerFactory.TYPE} and project key=$key"
    }.loadContainerFrom(element)
  }
}
