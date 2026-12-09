// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.facet.FacetManager
import com.intellij.facet.impl.FacetUtil
import com.intellij.facet.mock.AnotherMockFacet
import com.intellij.facet.mock.AnotherMockFacetType
import com.intellij.facet.mock.MockFacet
import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.project.ModuleListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.FacetEntityTypeId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyFacetEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.project.stateStore
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.addFacet
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.removeModule
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.workspaceModel.ide.impl.WorkspaceModelInitialTestContent
import com.intellij.workspaceModel.ide.impl.legacyBridge.facet.FacetManagerBridge
import com.intellij.workspaceModel.ide.impl.legacyBridge.facet.FacetModelBridge.Companion.findFacet
import com.intellij.workspaceModel.ide.impl.legacyBridge.facet.FacetModelBridge.Companion.findFacetEntity
import com.intellij.workspaceModel.ide.impl.legacyBridge.facet.ModifiableFacetModelBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.ModuleManagerBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.findModule
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import kotlin.test.assertNotNull
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

internal val MOCK_FACET_TYPE_ID = FacetEntityTypeId("MockFacetId")

@TestApplication
class FacetModelBridgeTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture
  private val projectRootDir: Path
    get() = project.stateStore.projectBasePath

  @TestDisposable
  lateinit var testDisposable: Disposable

  private val virtualFileManager: VirtualFileUrlManager
    get() = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()

  /**
   * The facets of a project loaded from the cache initialize in a coroutine that the project open does not await.
   */
  private fun waitForFacetInitialization(isInitialized: () -> Boolean) {
    runBlocking {
      waitUntil("The facet is not initialized", 10.seconds) { isInitialized() }
    }
  }

  @BeforeEach
  fun registerFacetType() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testDisposable) {}
    registerFacetType(MockFacetType(), testDisposable)
    registerFacetType(AnotherMockFacetType(), testDisposable)
  }

  @Test
  fun `test changed facet config saved correctly`() {
    val facetData = "mock"
    val module = project.createModule()
    val facet = MockFacet(module, facetData)
    val facetManager = FacetManager.getInstance(module)
    facetManager.createModifiableModel().let { modifiableModel ->
      modifiableModel.addFacet(facet)
      assertTrue(facet.configuration.data.isEmpty())
      facet.configuration.data = facetData
      runWriteActionAndWait { modifiableModel.commit() }
    }
    val facetConfigXml = FacetUtil.saveFacetConfiguration(facet)?.let { JDOMUtil.write(it) }

    val facetByType = facetManager.getFacetByType(MockFacetType.ID)
    assertNotNull(facetByType)
    assertEquals(facetData, facetByType.configuration.data)

    val facetEntity = WorkspaceModel.getInstance(project).currentSnapshot.entities(FacetEntity::class.java).first()
    assertEquals(facetConfigXml, facetEntity.configurationXmlTag)

    facetManager.createModifiableModel().let { modifiableModel ->
      modifiableModel as ModifiableFacetModelBridgeImpl
      assertEquals(facetConfigXml, modifiableModel.getEntity(facet)!!.configurationXmlTag)
    }
  }

  @Test
  fun `facet with caching`() {
    checkFacetLoadedFromCacheIsInitialized()
  }

  @Test
  fun `facet with caching is initialized when the registry key is off`() {
    Registry.get("ide.workspace.model.facets.init.after.tracked.libraries").setValue(false, testDisposable)
    checkFacetLoadedFromCacheIsInitialized()
  }

  private fun checkFacetLoadedFromCacheIsInitialized() {
    val builder = MutableEntityStorage.create()

    val baseDir = projectRootDir.resolve("test")
    val iprFile = baseDir.resolve("testProject.ipr")
    val configLocation = toConfigLocation(iprFile, virtualFileManager)
    val source = JpsProjectFileEntitySource.FileInDirectory(configLocation.baseDirectoryUrl, configLocation)

    builder addEntity ModuleEntity(name = "test", dependencies = emptyList(), entitySource = source) {
      this.moduleSettings = listOf(
        FacetEntity("MyFacet", MOCK_FACET_TYPE_ID, source) {
          configurationXmlTag = """<configuration data="foo" />"""
        }
      )
    }

    WorkspaceModelInitialTestContent.withInitialContent(builder.toSnapshot()) {
      val project = PlatformTestUtil.loadAndOpenProject(iprFile, testDisposable)
      Disposer.register(testDisposable, Disposable {
        PlatformTestUtil.forceCloseProjectWithoutSaving(project)
      })

      val module = ModuleManager.getInstance(project).findModuleByName("test") ?: fail("Module wasn't loaded")
      val facets = FacetManager.getInstance(module).allFacets
      val facet = assertThat(facets).singleElement().actual() as MockFacet
      assertEquals("MyFacet", facet.name)
      assertEquals("foo", facet.configuration.data)
      waitForFacetInitialization { facet.isInitialized }
    }
  }

  @Test
  fun `facet config immutable collections deserialization`() {
    val builder = MutableEntityStorage.create()

    val baseDir = projectRootDir.resolve("test")
    val iprFile = baseDir.resolve("testProject.ipr")
    val configLocation = toConfigLocation(iprFile, virtualFileManager)
    val source = JpsProjectFileEntitySource.FileInDirectory(configLocation.baseDirectoryUrl, configLocation)

    val moduleEntity = ModuleEntity(name = "test", dependencies = emptyList(), entitySource = source)

    builder addEntity FacetEntity("AnotherMockFacet", FacetEntityTypeId("AnotherMockFacetId"), source) {
      configurationXmlTag = """
        <AnotherFacetConfigProperties>
          <firstElement>
            <field>Android</field>
          </firstElement>
          <secondElement>
            <field>Spring</field>
          </secondElement>
        </AnotherFacetConfigProperties>"""
      module = moduleEntity
    }

    WorkspaceModelInitialTestContent.withInitialContent(builder.toSnapshot()) {
      val project = PlatformTestUtil.loadAndOpenProject(iprFile, testDisposable)
      Disposer.register(testDisposable, Disposable {
        PlatformTestUtil.forceCloseProjectWithoutSaving(project)
      })

      val module = ModuleManager.getInstance(project).findModuleByName("test") ?: fail("Module wasn't loaded")
      val facets = FacetManager.getInstance(module).allFacets
      val facet = assertThat(facets).singleElement().actual() as AnotherMockFacet
      assertEquals("AnotherMockFacet", facet.name)
      val configProperties = facet.configuration.myProperties
      assertEquals("Android", configProperties.firstElement[0])
      assertEquals("Spring", configProperties.secondElement[0])
      waitForFacetInitialization { facet.isInitialized }
    }
  }

  @Test
  fun `find facet`() {
    val module = project.createModule()
    val type = MockFacetType.getInstance()
    val data = "My facet configuration"

    val configuration = MockFacetConfiguration(data)
    val facet = module.addFacet(type, configuration)

    val storage = project.workspaceModel.currentSnapshot
    val facetEntity = storage.findFacetEntity(facet)
    assertNotNull(facetEntity, "No facet entry found")
    Assertions.assertEquals(module, facetEntity.module.findModule(storage), "Wrong module")
    assertThat(facetEntity.configurationXmlTag).describedAs("Wrong configuration").contains(data)
    Assertions.assertEquals(facet, storage.findFacet(facetEntity), "Failed to find facet by entity")
  }

  @Test
  fun `update facet configuration via entity`() {
    val module = project.createModule()
    val facet = module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("foo"))
    assertEquals("foo", facet.configuration.data)
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val facetEntity = builder.entities(FacetEntity::class.java).single()
        builder.modifyFacetEntity(facetEntity) {
          configurationXmlTag = """<configuration data="bar" />"""
        }
      }
    }
    assertEquals("bar", facet.configuration.data)
  }

  @Test
  fun `getting facets of a removed module`() {
    val module = project.createModule()
    module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("foo"))
    // The facet manager is obtained while the module is still alive, as a client may keep such a reference
    val facetManager = FacetManager.getInstance(module)
    assertThat(facetManager.allFacets).hasSize(1)

    // Clients like FacetEventsPublisher query facets from `moduleRemoved`, which is fired before the module is disposed
    val facetsInListener = mutableListOf<Int>()
    project.messageBus.connect(testDisposable).subscribe(ModuleListener.TOPIC, object : ModuleListener {
      override fun moduleRemoved(project: Project, module: Module) {
        facetsInListener.add(FacetManager.getInstance(module).allFacets.size)
      }
    })

    project.removeModule(module)

    // ModuleBridgeCleaner pins the storage of a removed module to the snapshot taken before the removal, so the module entity is still
    // resolvable and facets remain available to the listener instead of AlreadyDisposedException being thrown from
    // FacetModelBridge.getAllFacets
    assertEquals(listOf(1), facetsInListener)

    // After the disposal the client must stop instead. An empty facet list would trick it into creating a facet for a module which does not
    // exist anymore, so getAllFacets throws.
    assertTrue(module.isDisposed)
    assertThrows<AlreadyDisposedException> { facetManager.allFacets }
  }

  @Test
  fun `getting module facets after module rename`() {
    val module = project.createModule()
    val facet = module.addFacet(MockFacetType.getInstance(), MockFacetConfiguration("foo"))

    val diff = WorkspaceModel.getInstance(project).currentSnapshot.toBuilder()
    val modifiableModuleModel = (ModuleManager.getInstance(project) as ModuleManagerBridgeImpl).getModifiableModel(diff)
    val modifiableFacetModel = (FacetManager.getInstance(module) as FacetManagerBridge).createModifiableModel(diff)

    var existingFacet = assertThat(modifiableFacetModel.allFacets).singleElement().actual()
    assertEquals(facet.name, existingFacet.name)
    modifiableModuleModel.renameModule(module, "newModuleName")
    existingFacet = assertThat(modifiableFacetModel.allFacets).singleElement().actual()
    assertEquals(facet.name, existingFacet.name)
  }

  @Test
  fun `initialize internal facet`() {
    val module = project.createModule()
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val moduleEntity = builder.entities<ModuleEntity>().first()
        builder.modifyModuleEntity(moduleEntity) module@{
          builder addEntity FacetEntity("myName", MOCK_FACET_TYPE_ID, moduleEntity.entitySource) {
            this.module = this@module
            underlyingFacet = FacetEntity("anotherName", MOCK_FACET_TYPE_ID, moduleEntity.entitySource) {
              this.module = this@module
            }
          }
        }
      }
    }
    assertDoesNotThrow {
      FacetManager.getInstance(module).findFacet(MockFacetType.ID, "anotherName")
    }
  }
}