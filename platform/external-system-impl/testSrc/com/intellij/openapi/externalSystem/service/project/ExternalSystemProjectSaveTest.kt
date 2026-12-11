// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.project

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.platform.externalSystem.testFramework.TestExternalProjectSettings
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.platform.externalSystem.testFramework.toDataNode
import com.intellij.project.stateStore
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.Path
import kotlin.io.path.exists

@TestApplication
class ExternalSystemProjectSaveTest {
  companion object {
    private val projectFixture = projectFixture(
      pathFixture = testFixture { initialized(tempPathFixture().init().resolve("project.ipr")) {} },
      openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false),
      openAfterCreation = true,
    )
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `iml file of removed module is also removed`() {
    ExtensionTestUtil.addExtensions(ExternalSystemManager.EP_NAME, listOf(TestExternalSystemManager(project)), disposable)

    val model = com.intellij.platform.externalSystem.testFramework.project("MyProject", project.basePath!!) {
      module("Module1")
      module("Module2")
    }
    val nodes = model.toDataNode()
    applyProjectModel(listOf(nodes))
    runBlocking { project.stateStore.save() }

    val filePath = ModuleManager.getInstance(project).findModuleByName("Module1")!!.moduleFilePath
    assertTrue(Path(filePath).exists())

    val model2 = com.intellij.platform.externalSystem.testFramework.project("MyProject", project.basePath!!) {
      module("Module2")
    }
    applyProjectModel(listOf(model2.toDataNode()))
    runBlocking { project.stateStore.save() }

    assertFalse(Path(filePath).exists())
  }

  private fun applyProjectModel(nodes: List<DataNode<ProjectData>>) {
    val projectManager = ExternalProjectsManagerImpl.getInstance(project)
    for (node in nodes) {
      val projectSystemId = node.data.owner
      val settings = ExternalSystemApiUtil.getSettings(project, projectSystemId)
      val projectPath = node.data.linkedExternalProjectPath
      val isLinked = settings.linkedProjectsSettings.map { it.externalProjectPath }.contains(projectPath)
      if (!isLinked) {
        settings.linkProject(TestExternalProjectSettings().also { it.externalProjectPath = projectPath })
      }
      val externalModulePaths = ExternalSystemApiUtil.findAll(node, ProjectKeys.MODULE).map { it.data.linkedExternalProjectPath }.toSet()
      settings.getLinkedProjectSettings(projectPath)!!.setModules(externalModulePaths)

      timeoutRunBlocking {
          ProjectDataManager.getInstance().importData(node, project)
      }
      val projectInfo = InternalExternalProjectInfo(projectSystemId, projectPath, node)
      projectManager.updateExternalProjectData(projectInfo)
    }
  }
}