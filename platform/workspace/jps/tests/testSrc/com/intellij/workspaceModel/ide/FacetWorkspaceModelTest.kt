// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.facet.mock.AnotherMockFacetType
import com.intellij.facet.mock.MockFacetType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.workspaceModel.updateProjectModel
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@TestApplication
class FacetWorkspaceModelTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun registerFacetType() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testDisposable) {}
    com.intellij.facet.mock.registerFacetType(MockFacetType(), testDisposable)
    com.intellij.facet.mock.registerFacetType(AnotherMockFacetType(), testDisposable)
  }

  @Test
  fun `rootsChanged is not thrown when adding a facet`() {
    project.createModule()
    var rootsChangedCounter = 0
    project
      .getMessageBus()
      .connect(testDisposable)
      .subscribe<ModuleRootListener>(
        ModuleRootListener.TOPIC,
        object : ModuleRootListener {
          override fun rootsChanged(event: ModuleRootEvent) {
            rootsChangedCounter += 1
          }
        }
      )
    runWriteActionAndWait {
      project.workspaceModel.updateProjectModel { builder ->
        val moduleEntity = builder.entities(ModuleEntity::class.java).first()
        builder.modifyModuleEntity(moduleEntity) {
         this.moduleSettings += FacetEntity("myName", MOCK_FACET_TYPE_ID, moduleEntity.entitySource)
        }
      }
    }

    assertEquals(0, rootsChangedCounter, "rootsChanged must not be called on change of facets")
    assertFalse(project.messageBus.hasUndeliveredEvents(ModuleRootListener.TOPIC))
  }

  @Test
  fun `rootsChanged is not thrown when adding a facet as modifying the module`() {
    project.createModule()
    var rootsChangedCounter = 0
    project
      .getMessageBus()
      .connect(testDisposable)
      .subscribe<ModuleRootListener>(
        ModuleRootListener.TOPIC,
        object : ModuleRootListener {
          override fun rootsChanged(event: ModuleRootEvent) {
            rootsChangedCounter += 1
          }
        }
      )
    runWriteActionAndWait {
      project.workspaceModel.updateProjectModel { builder ->
        val moduleEntity = builder.entities(ModuleEntity::class.java).first()
        assertTrue(moduleEntity.facets.isEmpty())
        builder.modifyModuleEntity(moduleEntity) {
          this.moduleSettings = listOf(FacetEntity("myName", MOCK_FACET_TYPE_ID, moduleEntity.entitySource))
        }
      }
    }

    assertEquals(0, rootsChangedCounter, "rootsChanged must not be called on change of facets")
    assertFalse(project.messageBus.hasUndeliveredEvents(ModuleRootListener.TOPIC))
  }
}