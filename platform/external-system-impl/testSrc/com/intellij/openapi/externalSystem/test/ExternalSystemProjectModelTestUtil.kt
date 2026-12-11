// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.test

import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.platform.externalSystem.testFramework.TestExternalProjectSettings
import com.intellij.platform.externalSystem.testFramework.importData
import com.intellij.platform.externalSystem.testFramework.toDataNode
import java.io.File
import com.intellij.platform.externalSystem.testFramework.Project as ProjectModel

/**
 * Links each of [projectModels] to [project] with [TestExternalProjectSettings], imports its data, and updates the external project data.
 */
internal fun applyProjectModel(project: Project, vararg projectModels: ProjectModel) {
  val projectManager = ExternalProjectsManagerImpl.getInstance(project)
  for (node in projectModels.map { it.toDataNode() }) {
    val projectSystemId = node.data.owner
    val settings = ExternalSystemApiUtil.getSettings(project, projectSystemId)
    val projectPath = node.data.linkedExternalProjectPath
    val isLinked = settings.linkedProjectsSettings.map { it.externalProjectPath }.contains(projectPath)
    if (!isLinked) {
      settings.linkProject(TestExternalProjectSettings().also { it.externalProjectPath = projectPath })
    }
    val externalModulePaths = ExternalSystemApiUtil.findAll(node, ProjectKeys.MODULE).map { it.data.linkedExternalProjectPath }.toSet()
    settings.getLinkedProjectSettings(projectPath)!!.setModules(externalModulePaths)

    importData(node, project)
    val projectInfo = InternalExternalProjectInfo(projectSystemId, projectPath, node)
    projectManager.updateExternalProjectData(projectInfo)
  }
}

/**
 * Creates the directory [relativePath] in the base directory of [project] on disk, and refreshes it in the VFS.
 */
internal fun createProjectSubDirectory(project: Project, relativePath: String) {
  val file = File(project.basePath!!, relativePath)
  FileUtil.ensureExists(file)
  StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)
}
