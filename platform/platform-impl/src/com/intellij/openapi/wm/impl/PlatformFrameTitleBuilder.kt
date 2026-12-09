// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.impl.EditorTabPresentationUtil.getCustomEditorTabTitle
import com.intellij.openapi.fileEditor.impl.EditorTabPresentationUtil.getCustomEditorTabTitleAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.appendModuleName
import com.intellij.openapi.project.decorateWithLibraryName
import com.intellij.openapi.project.displayUrlRelativeToProject
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.VfsPresentationUtil
import com.intellij.openapi.wm.ex.isOwnLocationSuppressed
import com.intellij.ui.ExperimentalUI
import com.intellij.util.PathUtil
import com.intellij.util.PlatformUtils
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.SystemIndependent

open class PlatformFrameTitleBuilder : FrameTitleBuilder() {
  override fun getProjectTitle(project: Project): String {
    val basePath: @SystemIndependent @NonNls String = project.basePath ?: return project.name
    // a project with no location for the user shows only its name, see ProjectFrameCapability.SUPPRESS_OWN_LOCATION
    if (isOwnLocationSuppressed(project)) {
      return project.name
    }
    // only another frame owner with the same name asks for the path: a frame guest shares the frame and the name of its owner
    val frameOwner = IdeFrameGuests.frameOwnerOf(project)
    val otherSameNamed = IdeFrameGuests.openFrameOwners().any { it !== frameOwner && it.name == project.name }
    if (!otherSameNamed && !UISettings.getInstance().fullPathsInWindowHeader) {
      return project.name
    }

    return if (basePath == project.name && !UISettings.getInstance().fullPathsInWindowHeader) {
      "[${FileUtil.getLocationRelativeToUserHome(basePath)}]"
    }
    else {
      "${project.name} [${FileUtil.getLocationRelativeToUserHome(basePath)}]"
    }
  }

  override suspend fun getFileTitleAsync(project: Project, file: VirtualFile): String {
    EditorHistoryManager.preloadHistory(project)

    val overriddenTitle = getCustomEditorTabTitleAsync(project, file)
    return readAction {
      doGetFileTitle(
        overriddenTitle = overriddenTitle,
        file = file,
        project = project,
      )
    }
  }

  override fun getFileTitle(project: Project, file: VirtualFile): String {
    return doGetFileTitle(
      overriddenTitle = getCustomEditorTabTitle(project, file),
      file = file,
      project = project,
    )
  }
}

private fun doGetFileTitle(
  overriddenTitle: @NlsContexts.TabTitle String?,
  file: VirtualFile,
  project: Project,
): String {
  return when {
    overriddenTitle != null -> overriddenTitle
    PathUtil.getParentPath(file.path).isEmpty() -> file.presentableName
    UISettings.getInstance().fullPathsInWindowHeader && !ExperimentalUI.isNewUI() -> {
      displayUrlRelativeToProject(
        file = file,
        url = file.presentableUrl,
        project = project,
        isIncludeFilePath = true,
        moduleOnTheLeft = false,
      )
    }
    UISettings.getInstance().fullPathsInWindowHeader -> file.presentableUrl
    else -> {
      val fileIndex = ProjectRootManager.getInstance(project).fileIndex
      if (!fileIndex.isInContent(file)) {
        val pathWithLibrary = decorateWithLibraryName(file, project, file.presentableName)
        return pathWithLibrary ?: FileUtil.getLocationRelativeToUserHome(file.presentableUrl)
      }
      val fileTitle = VfsPresentationUtil.getPresentableNameForUI(project, file)
      if (PlatformUtils.isCidr() || PlatformUtils.isRider()) {
        fileTitle
      }
      else {
        appendModuleName(file = file, project = project, result = fileTitle, moduleOnTheLeft = false)
      }
    }
  }
}