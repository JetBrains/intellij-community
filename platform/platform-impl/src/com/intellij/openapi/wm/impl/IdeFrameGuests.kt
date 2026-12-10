// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderProvider
import com.intellij.openapi.wm.ex.WindowManagerEx
import org.jetbrains.annotations.ApiStatus

/**
 * The frame-guest queries of `WindowManagerEx` for the platform code that runs with and without a window manager.
 *
 * A frame has three projects that the platform keeps apart:
 * - the frame owner, [frameOwnerOf]: the project that owns the frame and its tool windows;
 * - the active project, [activeProjectOf]: the project that the frame UI gives to an action;
 * - the project of the tool-window manager of an action event, `getToolWindowManagerForEvent` in `ToolWindowManagerLifecycle.kt`:
 *   the manager of the tool window in the event context, else the manager of the frame owner.
 *
 * A frame guest is recorded through the window manager, see `WindowManagerEx.addFrameGuest`. A window manager that does not
 * exist yet, or that is no `WindowManagerEx`, holds no guest, so each query gives the answer of a project with a frame of its
 * own. The queries never create the window manager service.
 */
@ApiStatus.Internal
object IdeFrameGuests {
  /** The project that owns the frame that shows [project]: [project] itself unless it is a frame guest. */
  @JvmStatic
  fun frameOwnerOf(project: Project): Project = windowManager()?.getFrameOwner(project) ?: project

  /**
   * The frame owner of the project of [event], or `null` without a live project: the project whose manager shows the tool
   * windows of the frame of the event.
   */
  @JvmStatic
  fun frameOwnerOf(event: AnActionEvent): Project? = event.project?.takeIf { !it.isDisposed }?.let(::frameOwnerOf)

  /** Tells whether [project] is a frame guest, see `WindowManagerEx.isFrameGuest`. */
  @JvmStatic
  fun isFrameGuest(project: Project): Boolean = windowManager()?.isFrameGuest(project) == true

  /**
   * The frame guests of [frameOwner], in the order they joined. A hidden guest is one of them only with [includeHidden],
   * see [isHiddenGuest]: the frame UI lists it as no project.
   */
  @JvmStatic
  @JvmOverloads
  fun frameGuestsOf(frameOwner: Project, includeHidden: Boolean = false): List<Project> {
    val guests = windowManager()?.getFrameGuests(frameOwner) ?: return emptyList()
    return if (includeHidden) guests else guests.filterNot(::isHiddenGuest)
  }

  /**
   * Tells whether [project] is a frame guest that the frame UI lists as no project, see
   * [ProjectFrameCapability.HIDDEN_FRAME_GUEST]. Such a guest only shows editors in the frame of its owner.
   */
  @JvmStatic
  fun isHiddenGuest(project: Project): Boolean {
    if (project.isDisposed || !isFrameGuest(project)) return false
    return service<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.HIDDEN_FRAME_GUEST)
  }

  /**
   * The live projects that the frame of [project] shows: [project] first, then the owner of the frame and its other frame
   * guests. A project with a frame of its own and no frame guest is the only project of its frame.
   *
   * A frame guest that still opens is not one of them. Its services are not ready, and a failed open takes it out of the
   * frame with no close event. A hidden guest is one of them, see [isHiddenGuest]: the frame shows its editors.
   */
  @JvmStatic
  fun frameProjectsOf(project: Project): List<Project> {
    val frameOwner = frameOwnerOf(project)
    return (listOf(project, frameOwner) + frameGuestsOf(frameOwner, includeHidden = true)).distinct().filter { other ->
      !other.isDisposed && (other === project || other.isInitialized)
    }
  }

  /**
   * The projects that the frame of [frameOwner] shows, in the order to list them in the UI: [frameOwner] and its frame guests.
   * A [ProjectFrameProjectOrderProvider] gives the order. Without one, [frameOwner] is first, and the frame guests follow
   * in the order they joined. A hidden guest is not in the list, see [isHiddenGuest].
   */
  @JvmStatic
  fun orderedProjectsOf(frameOwner: Project): List<Project> {
    val projects = listOf(frameOwner) + frameGuestsOf(frameOwner)
    val order = ProjectFrameProjectOrderProvider.EP_NAME.extensionsIfPointIsRegistered.firstNotNullOfOrNull { it.getProjectOrder(frameOwner) }
                ?: return projects
    // a stable sort: the projects that the order lacks keep their order after the listed ones
    return projects.sortedBy { project -> order.indexOf(project).let { if (it < 0) Int.MAX_VALUE else it } }
  }

  /** The open projects that have a frame of their own: every open project except the frame guests. */
  @JvmStatic
  fun openFrameOwners(): List<Project> {
    val record = windowManager()
    val openProjects = ProjectManager.getInstance().openProjects
    return if (record == null) openProjects.asList() else openProjects.filter { !record.isFrameGuest(it) }
  }

  /**
   * The active project of the frame that shows [project] for the UI, see `WindowManagerEx.getActiveProject`.
   * A guest that is not initialized, because it still opens or closes, gives way to the owner of the frame.
   */
  @JvmStatic
  fun activeProjectOf(project: Project): Project {
    val record = windowManager() ?: return project
    val active = record.getActiveProject(project)
    return if (active === project || active.isInitialized) active else record.getFrameOwner(project)
  }

  /**
   * The project that the title of the frame of [frameOwner] names. While the title shows a file, this is the active project
   * of the frame, because the file is a file of that project. A title without a file names [frameOwner]. So does a title
   * with a file of a hidden guest, see [isHiddenGuest].
   */
  @JvmStatic
  fun titleProjectOf(frameOwner: Project, showsFile: Boolean): Project {
    if (!showsFile) return frameOwner
    return activeProjectOf(frameOwner).takeUnless(::isHiddenGuest) ?: frameOwner
  }

  private fun windowManager(): WindowManagerEx? {
    return ApplicationManager.getApplication()?.serviceIfCreated<WindowManager>() as? WindowManagerEx
  }
}
