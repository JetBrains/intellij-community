// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.util

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestUtil.TEST_EXTERNAL_SYSTEM_ID
import com.intellij.platform.externalSystem.testFramework.Project
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.platform.externalSystem.testFramework.toDataNode
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class HeavyGradleUtilTest {

  companion object {
    private val projectFixture = projectFixture(
      openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false),
      openAfterCreation = true,
    )
  }

  private val project get() = projectFixture.get()

  private val projectPath get() = project.basePath!!

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    ExtensionTestUtil.addExtensions(ExternalSystemManager.EP_NAME, listOf(TestExternalSystemManager(project)), testRootDisposable)
  }

  @Test
  fun `test find module data`(): Unit = timeoutRunBlocking {
    val projectNode =
      project(systemId = GradleConstants.SYSTEM_ID) {
        module("root", moduleFilePath = "root") {
          module("root.main", moduleFilePath = "root/main")
          module("root.test", moduleFilePath = "root/test")
        }
        module("module", moduleFilePath = "module", externalProjectPath = "$projectPath/module") {
          module("module.main", moduleFilePath = "module/main", externalProjectPath = "$projectPath/module")
          module("module.test", moduleFilePath = "module/test", externalProjectPath = "$projectPath/module")
        }
      }

    val linkedProjectNode =
      project(systemId = GradleConstants.SYSTEM_ID, projectPath = "$projectPath/linked") {
        module("linked", moduleFilePath = "linked", externalProjectPath = "$projectPath/linked") {
          module("linked.main", moduleFilePath = "linked/main", externalProjectPath = "$projectPath/linked")
          module("linked.test", moduleFilePath = "linked/test", externalProjectPath = "$projectPath/linked")
        }
      }

    applyProjectModel(projectNode, linkedProjectNode)
    assertGradleModuleData(mapOf(
      "root" to "root", "root.main" to "root", "root.test" to "root",
      "module" to "module", "module.main" to "module", "module.test" to "module",
      "linked" to "linked", "linked.main" to "linked", "linked.test" to "linked"
    ))
  }

  private fun assertGradleModuleData(modules: Map<String, String>) {
    val moduleManager = ModuleManager.getInstance(project)
    for ((name, path) in modules) {
      val module = moduleManager.findModuleByName(name)
      checkNotNull(module) { "Module '$name' isn't exist" }
      val moduleData = GradleUtil.findGradleModuleData(module)
      checkNotNull(moduleData) { "Data of module '$name' isn't exist" }
      assertEquals(path, moduleData.data.moduleFileDirectoryPath)
    }
  }

  private fun project(
    name: String = "project",
    projectPath: String = this.projectPath,
    systemId: ProjectSystemId = TEST_EXTERNAL_SYSTEM_ID,
    init: Project.() -> Unit,
  ): Project {
    return com.intellij.platform.externalSystem.testFramework.project(name, projectPath, systemId, init)
  }

  private suspend fun applyProjectModel(vararg projectModels: Project) {
    applyProjectModel(projectModels.map { it.toDataNode() })
  }

  private suspend fun applyProjectModel(nodes: List<DataNode<ProjectData>>) {
    val projectManager = ExternalProjectsManagerImpl.getInstance(project)
    for (node in nodes) {
      val projectSystemId = node.data.owner
      val settings = ExternalSystemApiUtil.getSettings(project, projectSystemId)
      val projectPath = node.data.linkedExternalProjectPath
      val isLinked = settings.linkedProjectsSettings.map { it.externalProjectPath }.contains(projectPath)
      if (!isLinked) {
        settings.linkProject(GradleProjectSettings().also { it.externalProjectPath = projectPath })
      }
      val externalModulePaths = ExternalSystemApiUtil.findAll(node, ProjectKeys.MODULE).map { it.data.linkedExternalProjectPath }.toSet()
      settings.getLinkedProjectSettings(projectPath)!!.setModules(externalModulePaths)

      withModalProgress(project, "Import project data from data nodes") {
        ProjectDataManager.getInstance().importData(node, project)
      }
      val projectInfo = InternalExternalProjectInfo(projectSystemId, projectPath, node)
      projectManager.updateExternalProjectData(projectInfo)
    }
  }
}