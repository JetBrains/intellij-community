// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.workspace

import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus

/**
 * Thread-safe service container shared by a workspace host and its member projects.
 * A standalone project has its own workspace. Use [Project.workspace] to access it.
 * In a data context, use `CommonDataKeys.WORKSPACE` or `AnActionEvent.getWorkspace()`.
 *
 * Register a workspace service with `<workspaceService>` or `@Service(Service.Level.WORKSPACE)`
 * in a module that depends on `intellij.platform.frontend`.
 * A shared module can also declare a workspace service when the UI of the service runs on the backend in split mode.
 * A shared module can also declare a workspace service when it owns the UI classes of the service.
 * An example is the file editor manager in `intellij.platform.ide.impl`.
 * Constructors of workspace services, listeners, and extensions can take a [Workspace], a `CoroutineScope`, or both in that order.
 *
 * When the last project closes, the platform disposes its project services before the workspace services.
 * When a plugin unloads, the platform disposes its workspace services before its project services.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface Workspace : ComponentManager {
  /**
   * A snapshot of the projects that the user works with in this workspace.
   * A standalone project is the one project of its workspace.
   * In a workspace of member projects, the list holds the open member projects in the order of the workspace.
   * Member projects appear after they open. The host project of such a workspace is not in the list.
   */
  val projects: List<Project>

  /**
   * The host project of this workspace. It is in [projects] only when it is a standalone project.
   *
   * This property is an adapter for a legacy consumer: workspace code that calls an API that takes a `Project`.
   * New code must not use it. Use the project of the element that the code handles, or a workspace service.
   * A legacy consumer opts in on each declaration that uses it, see [LegacyWorkspaceHostApi].
   */
  @LegacyWorkspaceHostApi
  @get:ApiStatus.Internal
  val hostProject: Project
}
