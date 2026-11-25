// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.DelegatingComponentManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.ProjectWorkspaceComponentManager
import com.intellij.openapi.workspace.workspace
import org.jetbrains.annotations.TestOnly

/** A workspace of several projects. Its projects are the open projects of this workspace, with the host first. */
@TestOnly
@OptIn(LegacyWorkspaceHostApi::class)
internal class TwoProjectTestWorkspace(override val hostProject: Project) : Workspace, DelegatingComponentManagerEx {
  private val container = ProjectWorkspaceComponentManager(hostProject = hostProject)

  override val delegateComponentManager: ComponentManagerEx
    get() = container

  override val projects: List<Project>
    get() = ProjectManager.getInstance().openProjects.filter { it.workspace === this }.sortedBy { it !== hostProject }

  init {
    container.initForWorkspace(this)
  }

  override fun <T : Any?> getUserData(key: Key<T?>): T? = container.getUserData(key)

  override fun <T : Any?> putUserData(key: Key<T?>, value: T?) {
    container.putUserData(key, value)
  }
}
