// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.TestModuleProperties
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.TestModulePropertiesEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.jps.entities.testProperties
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.workspace.ide.Source
import com.intellij.workspaceModel.ide.impl.jps.serialization.copyAndLoadProject
import com.intellij.workspaceModel.ide.legacyBridge.ModuleBridge
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@TestApplication
class ModuleTestPropertiesTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture

  @Test
  fun `check test properties updated correctly with workspace`() {
    val mainModule = project.createModule() as ModuleBridge

    val testModuleName = "foo.text"
    val testModule = project.createModule(testModuleName) as ModuleBridge
    val testModuleProperties = TestModuleProperties.getInstance(testModule)
    assertNull(testModuleProperties.productionModule)
    assertNull(testModuleProperties.productionModuleName)

    val workspaceModel = WorkspaceModel.getInstance(project)

    assertThat(workspaceModel.currentSnapshot.entities(TestModulePropertiesEntity::class.java).toList()).isEmpty()

    runWriteActionAndWait {
      workspaceModel.updateProjectModel { builder ->
        val moduleEntity = builder.resolve(testModule.moduleEntityId)
        builder.modifyModuleEntity(moduleEntity!!) {
          this.testProperties = TestModulePropertiesEntity(ModuleId(mainModule.name), Source)
        }
      }
    }

    assertThat(workspaceModel.currentSnapshot.entities(TestModulePropertiesEntity::class.java).toList()).isNotEmpty()

    assertSame(mainModule, testModuleProperties.productionModule)
    assertEquals(mainModule.name, testModuleProperties.productionModuleName)
  }

  @Test
  fun `check test properties loading`() {
    val mainModuleName = "foo"
    val testModuleName = "foo.test"

    val projectPath = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/moduleTestProperties")
    val virtualFileUrlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    val storage = copyAndLoadProject(projectPath, virtualFileUrlManager).storage

    val mainModuleEntity = storage.resolve(ModuleId(mainModuleName))
    val testModuleEntity = storage.resolve(ModuleId(testModuleName))
    assertNotNull(mainModuleEntity)
    assertNotNull(testModuleEntity)
    val testProperties = testModuleEntity.testProperties
    assertNotNull(testProperties)
    assertEquals(ModuleId(mainModuleName), testProperties.productionModuleId)
  }
}