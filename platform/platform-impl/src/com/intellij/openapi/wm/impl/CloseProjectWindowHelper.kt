// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.GeneralSettings
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.lightEdit.LightEditService
import com.intellij.ide.welcomeScreen.WelcomeAccessPoint
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.ex.getWelcomeScreenProjectProvider
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.ui.mac.MacMenuSettings
import com.intellij.ui.tabs.ProjectTabsComponent
import com.intellij.ui.tabs.ProjectTabsManager
import com.intellij.ui.tabs.WindowTabsManager
import com.intellij.util.PlatformUtils
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
open class CloseProjectWindowHelper {
  @ApiStatus.Internal
  companion object {
    /** This key may be used to for a specific behaviour when project is closing for particular projects */
    val SHOW_WELCOME_FRAME_FOR_PROJECT: Key<Boolean> = Key.create("Show.Welcome.Frame.For.Project")
  }

  protected open val isMacSystemMenu: Boolean
    get() = SystemProperties.getBooleanProperty("idea.test.isMacSystemMenu", MacMenuSettings.isSystemMenu)

  private val isShowWelcomeScreen: Boolean
    get() = isMacSystemMenu && isShowWelcomeScreenFromSettings

  protected open val isShowWelcomeScreenFromSettings: Boolean
    get() = GeneralSettings.getInstance().isShowWelcomeScreen

  @ApiStatus.Internal
  protected open fun couldReturnToWelcomeScreen(projects: Array<Project>): Boolean {
    return projects.any { project -> couldReturnToWelcomeScreen(project) }
  }

  @ApiStatus.Internal
  protected open fun isMacOsTabbedProjectView(project: Project?): Boolean {
    if (!SystemInfo.isMac) {
      return false
    }
    val projectFrame = WindowManager.getInstance().getFrame(project) ?: return false
    return ProjectTabsManager.isTabbedWindow(projectFrame)
  }

  @ApiStatus.Internal
  protected open fun isCloseTab(project: Project?): Boolean {
    project ?: return false

    val frame = WindowManager.getInstance().getFrame(project) ?: return false
    return frame.rootPane.getClientProperty(ProjectTabsComponent.CLOSE_TAB_KEY) == true
  }

  /**
   * Returns the projects of the [WindowTabsManager] tab group of [project] when the close of the frame closes the whole group.
   * Returns an empty list when the frame closes only its own tab, or when the frame is not in a tab group.
   */
  @ApiStatus.Internal
  protected open fun getTabGroupProjectsToClose(project: Project?): List<Project> {
    if (project == null || !WindowTabsManager.enabled || isCloseTab(project)) {
      return emptyList()
    }
    val frame = WindowManager.getInstance().getFrame(project) ?: return emptyList()
    return WindowTabsManager.getTabGroupProjects(frame)
  }

  @RequiresEdt
  open fun windowClosing(project: Project?) {
    WriteIntentReadAction.run {
      val tabGroupProjects = getTabGroupProjectsToClose(project)
      if (project != null && tabGroupProjects.isNotEmpty()) {
        closeTabGroupAndShowWelcomeFrameIfNoProjectOpened(project, tabGroupProjects)
        return@run
      }

      val numberOfOpenedProjects = getNumberOfOpenedProjects()
      val isMacOsTabbedProjectView = isMacOsTabbedProjectView(project)

      // Exit on Linux and Windows if the only opened project frame is closed.
      // On macOS behavior is different - to exit app, quit action should be used, otherwise welcome frame is shown.
      // If the Welcome screen is disabled, behavior on all OS is the same.
      if (!isMacOsTabbedProjectView && numberOfOpenedProjects > 1 ||
          isMacOsTabbedProjectView && isCloseTab(project) ||
          isMacOsTabbedProjectView && couldReturnToWelcomeScreen(projects = WindowManager.getInstance().allProjectFrames.mapNotNull { it.project }.toTypedArray()) ||
          serviceIfCreated<LightEditService>()?.project != null ||
          (numberOfOpenedProjects == 1 && couldReturnToWelcomeScreen(project))
        ) {
        closeProjectAndShowWelcomeFrameIfNoProjectOpened(project)
      }
      else {
        quitApp()
      }
    }
  }

  /** The open projects that have a frame of their own. A frame guest shows in the frame of another project. */
  protected open fun getNumberOfOpenedProjects(): Int = IdeFrameGuests.openFrameOwners().size

  @RequiresEdt
  protected open fun closeProjectAndShowWelcomeFrameIfNoProjectOpened(project: Project?) {
    closeProjectsAndShowWelcomeFrameIfNoProjectOpened(project, emptyList())
  }

  /**
   * Closes [tabGroupProjects] in one pass, and [project] as the last one.
   * Then shows the welcome screen once, when no project stays open.
   */
  @RequiresEdt
  protected open fun closeTabGroupAndShowWelcomeFrameIfNoProjectOpened(project: Project, tabGroupProjects: List<Project>) {
    closeProjectsAndShowWelcomeFrameIfNoProjectOpened(project, tabGroupProjects)
  }

  @RequiresEdt
  private fun closeProjectsAndShowWelcomeFrameIfNoProjectOpened(project: Project?, otherProjects: List<Project>) {
    SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
      for (other in otherProjects) {
        if (other !== project && other.isOpen) {
          closeAndDisposeProject(other, keepFrame = false)
        }
      }
      if (project != null && project.isOpen) {
        // the welcome screen project opens in the frame of the last closed project
        val keepFrame = getNumberOfOpenedProjects() == 1 && opensWelcomeScreenProjectAfterClose(project)
        closeAndDisposeProject(project, keepFrame)
      }
      ApplicationManager.getApplication().messageBus.syncPublisher(AppLifecycleListener.TOPIC).projectFrameClosed()
      SaveAndSyncHandler.getInstance().scheduleSave(task = SaveAndSyncHandler.SaveTask(forceSavingAllSettings = true),
                                                    forceExecuteImmediately = true)
    }
    WelcomeFrame.showIfNoProjectOpened()
  }

  protected open fun quitApp() {
    ApplicationManager.getApplication().exit()
  }

  private fun couldReturnToWelcomeScreen(project: Project?): Boolean {
    return project?.let { SHOW_WELCOME_FRAME_FOR_PROJECT.get(project) }
           ?: (isShowWelcomeScreen && !PlatformUtils.isDataGrip())
  }

}

/**
 * Returns `true` if closing [projectToClose] as the last open project
 * opens the welcome screen project, or `false` if no welcome screen project opens.
 */
internal fun opensWelcomeScreenProjectAfterClose(projectToClose: Project): Boolean {
  return opensWelcomeScreenProject() && !WelcomeScreenProjectProvider.isWelcomeScreenProject(projectToClose)
}

/** Returns `true` if the product opens the welcome screen project when no project is open. */
internal fun opensWelcomeScreenProject(): Boolean {
  // JetBrains Client doesn't have its own non-modal welcome screen.
  return !PlatformUtils.isJetBrainsClient() && WelcomeAccessPoint.isAvailable() && getWelcomeScreenProjectProvider() != null
}

/**
 * Closes [project] with the regular close flow.
 * When [keepFrame] is `true`, the frame of [project] stays open, and the next project that opens reuses it.
 *
 * @return true on success. Returns `false` when a listener vetoes the close.
 */
@RequiresEdt
internal fun closeAndDisposeProject(project: Project, keepFrame: Boolean): Boolean {
  if (!keepFrame) {
    return ProjectManager.getInstance().closeAndDispose(project)
  }
  return WindowManagerEx.getInstanceEx().withFrameReuseEnabled().use {
    ProjectManager.getInstance().closeAndDispose(project)
  }
}
