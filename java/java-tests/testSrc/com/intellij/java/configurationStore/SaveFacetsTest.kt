// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.configurationStore

import com.intellij.facet.FacetManager
import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.facet.mock.runWithRegisteredFacetTypes
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.workspace.jps.CustomModuleEntitySource
import com.intellij.platform.workspace.jps.JpsFileEntitySource
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.ModuleCustomImlDataEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.customImlData
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.addFacet
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.removeFacet
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContentOf
import com.intellij.workspaceModel.ide.getJpsProjectConfigLocation
import org.jetbrains.jps.model.serialization.JpsProjectLoader
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class SaveFacetsTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(disposable, {})
  }

  @Test
  fun `single facet`() {
    registerFacetType(MockFacetType(), disposable)
    val module = project.createModule("foo")
    module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("my-data"))
    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("single-facet")))
  }

  @Test
  fun `single invalid facet`() {
    val module = project.createModule("foo")
    runWithRegisteredFacetTypes(MockFacetType()) {
      module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("my-data"))
    }
    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("single-facet")))
  }

  @Test
  fun `facet in module with custom storage`() {
    class SampleCustomModuleSource(override val internalSource: JpsFileEntitySource) : EntitySource, CustomModuleEntitySource
    val workspaceModel = WorkspaceModel.getInstance(project)
    val moduleDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectDir)!!.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
    val source = SampleCustomModuleSource(
      JpsProjectFileEntitySource.FileInDirectory(moduleDir, getJpsProjectConfigLocation(project)!!))
    runWriteActionAndWait {
      workspaceModel.updateProjectModel {
        it addEntity ModuleEntity("foo", listOf(ModuleSourceDependency), source) {
          this.customImlData = ModuleCustomImlDataEntity(HashMap(mapOf(JpsProjectLoader.CLASSPATH_ATTRIBUTE to SampleCustomModuleRootsSerializer.ID)),
                                                         source)
        }
      }
    }
    val module = ModuleManager.getInstance(project).findModuleByName("foo")!!
    registerFacetType(MockFacetType(), disposable)
    module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("my-data"))
    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("facet-in-module-with-custom-storage")))

    runWriteActionAndWait {
      workspaceModel.updateProjectModel {
        val moduleEntity = it.entities(ModuleEntity::class.java).single()
        it.modifyModuleEntity(moduleEntity) {
          dependencies = mutableListOf(ModuleSourceDependency, InheritedSdkDependency)
        }
      }
    }

    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("facet-in-module-with-custom-storage")))

    runWriteActionAndWait {
      val facet = FacetManager.getInstance(module).getFacetByType(MockFacetType.ID)!!
      facet.configuration.data = "changed"
      FacetManager.getInstance(module).facetConfigurationChanged(facet)
    }

    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("facet-in-module-with-custom-storage-changed")))
  }

  @Test
  fun `remove last facet`() {
    registerFacetType(MockFacetType(), disposable)
    val module = project.createModule("foo")
    val facet = module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("my-data"))
    project.saveProjectState()
    removeFacet(facet)
    project.saveProjectState()
    projectDir.assertMatches(directoryContentOf(configurationStoreTestDataRoot.resolve("single-module")))
  }

}