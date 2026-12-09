// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.welcomeScreen

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Constraints
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.HTMLVirtualFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getOpenedProjects
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.openapi.wm.ex.getWelcomeScreenProjectProvider
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.Graphics
import java.io.IOException
import java.nio.file.Path
import javax.swing.Icon
import kotlin.io.path.exists
import kotlin.io.path.isSameFileAs

@ApiStatus.Internal
object WelcomeUtils {
  fun addWelcomeProjectNewAction(initEvent: AnActionEvent, project: Project?, group: DefaultActionGroup) {
    if (project == null || !isWelcomeProject(project)) {
      return
    }

    group.getChildren(initEvent).forEach {
      if (it.templateText == "Project…") { // TODO: move to WelcomeScreenProjectProvider but needs new module depends
        group.remove(it)
      }
    }

    // TODO: better way to handle empty action groups
    // TODO: inline one action in group

    if (getWelcomeScreenProjectProvider()?.addWelcomeProjectNewAction() != true) {
      return
    }

    group.add(ActionManager.getInstance().getAction("NonModalWelcomeScreen.LeftTabActions.New"), Constraints.FIRST)
  }

  /**
   * Returns the group whose actions are the New submenu of the File menu in the welcome [project].
   * A product registers the group `NonModalWelcomeNewInMenuGroup` to get this submenu.
   * Returns null for another project, and when the product registers no such group. Then the submenu has the platform actions.
   */
  @JvmStatic
  fun getWelcomeProjectNewInMenuGroup(project: Project?): ActionGroup? {
    if (project == null || !isWelcomeProject(project)) {
      return null
    }
    return ActionManager.getInstance().getAction("NonModalWelcomeNewInMenuGroup") as? ActionGroup
  }

  fun getGotoWelcomeProjectAction(): AnAction? {
    if (!WelcomeAccessPoint.isAvailable()) {
      return null
    }

    val provider = getWelcomeScreenProjectProvider() ?: return null
    if (!provider.showHomeActionInProjectWidget()) {
      return null
    }
    val path = WelcomeScreenProjectProvider.getWelcomeScreenProjectPath() ?: return null

    val name = provider.getWelcomeScreenProjectName()

    return object : WelcomeReopenProjectActionBase(path, name) {}
  }

  @JvmStatic
  fun isSingleWelcomeProjectWithoutConfirmation(): Boolean {
    val project = getOpenedProjects().singleOrNull()
    return project != null && isWelcomeProject(project) && isNoUserDataOpened(FileEditorManager.getInstance(project))
  }

  suspend fun noCheckOpenConfirmation(project: Project): Boolean {
    return isWelcomeProject(project) && isNoUserDataOpened(project.serviceAsync<FileEditorManager>())
  }

  private fun isNoUserDataOpened(manager: FileEditorManager): Boolean {
    val editors = manager.allEditors
    return editors.isEmpty() || editors.all { it.getFile() is HTMLVirtualFile || isAirWelcomeTab(it.file) }
  }

  private fun isAirWelcomeTab(file: VirtualFile): Boolean {
    return file.name == "welcome" && file.fileSystem.protocol == "air-welcome"
  }

  fun getWelcomeProjectIcon(project: Project): Icon? {
    if (WelcomeAccessPoint.isAvailable() && isWelcomeProject(project)) {
      return object : Icon {
        private val icon = AllIcons.General.Home

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
          icon.paintIcon(c, g, x, y - JBUI.scale(1))
        }

        override fun getIconWidth() = icon.iconWidth

        override fun getIconHeight() = icon.iconHeight
      }
    }
    return null
  }

  fun hideRunWidgetForWelcomeProject(project: Project): Boolean {
    if (isWelcomeProject(project)) {
      val provider = getWelcomeScreenProjectProvider() ?: return true
      return !provider.showRunWidget()
    }
    return false
  }

  @JvmStatic
  fun isWelcomeProject(project: Project): Boolean {
    @Suppress("DEPRECATION")
    return ProjectFrameCapabilitiesService.getInstanceSync().has(project, ProjectFrameCapability.WELCOME_EXPERIENCE)
  }

  @JvmStatic
  fun isWelcomeProjectHome(path: Path): Boolean {
    val home = WelcomeScreenProjectProvider.getWelcomeScreenProjectPath()?.toAbsolutePath()?.normalize() ?: return false
    val target = path.toAbsolutePath().normalize()
    if (FileUtil.pathsEqual(target.toString(), home.toString())) {
      return true
    }
    return try {
      target.exists() && home.exists() && target.isSameFileAs(home)
    }
    catch (_: IOException) {
      false
    }
  }
}