// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.facet.mock.AnotherMockFacetType
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ExternalStorageConfigurationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.ex.ProjectManagerEx.Companion.getInstanceEx
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.backend.workspace.GlobalWorkspaceModelCache
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.eel.provider.LocalEelMachine
import com.intellij.platform.workspace.jps.JpsImportedEntitySource
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.serialization.impl.FileInDirectorySourceNames
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectSerializersImpl
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.EntityStorageSerializer
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.OpenProjectTaskBuilder
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.useProject
import com.intellij.testFramework.utils.io.createFile
import com.intellij.util.io.delete
import com.intellij.workspaceModel.ide.ProjectSynchronizerUtil
import com.intellij.workspaceModel.ide.getJpsProjectConfigLocation
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModelRegistry
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheSerializer
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import com.intellij.workspaceModel.ide.impl.createJpsProjectUrlRelativizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import java.nio.file.Files
import java.util.stream.Collectors
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@TestApplication
class ProjectSynchronizerUtilTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture

  @TestDisposable
  lateinit var testDisposable: Disposable

  private val tempDir by vfsDeletedTempPathFixture()

  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    WorkspaceModelCacheImpl.forceEnableCaching(testDisposable)
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    registerFacetType(MockFacetType(), testDisposable)
    registerFacetType(AnotherMockFacetType(), testDisposable)
  }

  @AfterEach
  fun tearDown() {
    WorkspaceModelCacheImpl.testCacheFile = null
  }

  @Test
  fun `test just loading with existing cache`() {
    val projectFile = projectFile("moduleAdded/after")
    val projectData = copyAndLoadProject(projectFile, virtualFileManager)
    saveToCache(projectData)

    val project = runBlocking { loadProject(projectData.projectDir) }

    val workspaceModel = WorkspaceModel.getInstance(project) as WorkspaceModelImpl
    assertTrue(workspaceModel.loadedFromCache)
    checkSerializersConsistency(project)
  }

  private fun checkSerializersConsistency(project: Project) {
    val workspaceModel = WorkspaceModel.getInstance(project)
    val storage = workspaceModel.currentSnapshot
    val serializers = JpsProjectModelSynchronizer.getInstance(project).getSerializers()
    val unloadedEntitiesStorage = (workspaceModel as WorkspaceModelInternal).currentSnapshotOfUnloadedEntities
    serializers.checkConsistency(getJpsProjectConfigLocation(project)!!, storage, unloadedEntitiesStorage,
                                 workspaceModel.getVirtualFileUrlManager())
  }

  @Test
  fun `test module added`() {
    val projectFile = projectFile("moduleAdded/before")
    val projectFileAfter = projectFile("moduleAdded/after")
    val projectData = copyAndLoadProject(projectFile, virtualFileManager)
    val storage = projectData.storage

    assertTrue("xxx" !in storage.entities<ModuleEntity>().map { it.name })

    saveToCache(projectData)

    val (afterProjectFiles, _) = copyProjectFiles(projectFileAfter)
    val project = runBlocking { loadProject(afterProjectFiles) }

    waitAndAssert(1_000, "xxx module isn't found") {
      "xxx" in ModuleManager.getInstance(project).modules.map { it.name }
    }

    assertTrue((WorkspaceModel.getInstance(project) as WorkspaceModelImpl).loadedFromCache)
    checkSerializersConsistency(project)
  }

  @Test
  fun `add library to project loaded from cache`() {
    val projectData = copyAndLoadProject(sampleDirBasedProjectFile, virtualFileManager)
    saveToCache(projectData)

    //we reset 'nextId' property to emulate JVM restart; after we decouple serialization logic from IDE classes (as part of IDEA-252970),
    //it'll be possible to create a proper tests which prepares the cache in a separate JVM process
    JpsProjectFileEntitySource.FileInDirectory.resetId()

    runBlocking {
      val project = loadProject(projectData.projectDir)
      withContext(Dispatchers.EDT) {
        ApplicationManager.getApplication().runWriteAction {
          LibraryTablesRegistrar.getInstance().getLibraryTable(project).createLibrary("foo")
        }
      }
      val storage = WorkspaceModel.getInstance(project).currentSnapshot
      JpsProjectModelSynchronizer.getInstance(project).getSerializers().saveAllEntities(storage, projectData.configLocation)
    }
    val librariesFolder = projectData.projectDir.toPath().resolve(".idea/libraries/")
    val librariesPaths = Files.list(librariesFolder).use { it.collect(Collectors.toList()).sorted() }
    assertEquals(4, librariesPaths.size)
    assertThat(librariesPaths.map { it.fileName.toString() }).containsAll(listOf("foo.xml", "jarDir.xml", "junit.xml", "log4j.xml"))
    assertTrue(librariesPaths[0].readText().contains("library name=\"foo\""))
    assertTrue(librariesPaths[1].readText().contains("library name=\"jarDir\""))
    assertTrue(librariesPaths[2].readText().contains("library name=\"junit\""))
    assertTrue(librariesPaths[3].readText().contains("library name=\"log4j\""))
  }

  @Test
  fun `check entity source reuse at project loading from idea folder`() {
    val projectFile = projectFile("internalStorage")
    val projectData = copyAndLoadProject(projectFile, virtualFileManager)
    val fileInDirectorySourceNames = FileInDirectorySourceNames.from(projectData.storage)

    val originalBuilder = MutableEntityStorage.create()
    val unloadedEntitiesBuilder = MutableEntityStorage.create()
    val orphanage = MutableEntityStorage.create()
    val configLocation = toConfigLocation(projectData.projectDir.toPath(), virtualFileManager)
    val serializers = loadProject(configLocation, originalBuilder, orphanage, virtualFileManager, com.intellij.platform.workspace.jps.UnloadedModulesNameHolder.DUMMY,
                                  unloadedEntitiesBuilder,
                                  fileInDirectorySourceNames) as JpsProjectSerializersImpl
    val loadedProjectData = LoadedProjectData(originalBuilder.toSnapshot(), orphanage.toSnapshot(), unloadedEntitiesBuilder.toSnapshot(),
                                              serializers,
                                              configLocation, projectFile)
    serializers.checkConsistency(configLocation, loadedProjectData.storage, loadedProjectData.unloadedEntitiesStorage, virtualFileManager)

    assertThat(projectData.storage.entities<ModuleEntity>().map {
      assertTrue(it.entitySource is JpsProjectFileEntitySource.FileInDirectory)
      it.entitySource
    }.toList())
      .containsAll(loadedProjectData.storage.entities<ModuleEntity>().map { it.entitySource }.toList())
    assertThat(projectData.storage.entities(LibraryEntity::class.java).map {
      assertTrue(it.entitySource is JpsProjectFileEntitySource.FileInDirectory)
      it.entitySource
    }.toList())
      .containsAll(loadedProjectData.storage.entities(LibraryEntity::class.java).map { it.entitySource }.toList())
    assertThat(projectData.storage.entities(FacetEntity::class.java).map {
      assertTrue(it.entitySource is JpsProjectFileEntitySource.FileInDirectory)
      it.entitySource
    }.toList())
      .containsAll(loadedProjectData.storage.entities(FacetEntity::class.java).map { it.entitySource }.toList())
  }

  @Test
  fun `check entity source reuse at project loading from external system folder`() {
    val testCacheFilesDir = projectFile("externalStorage")
    val (projectDir, _) = copyProjectFiles(testCacheFilesDir)

    val externalStorageConfigurationManager = ExternalStorageConfigurationManager.getInstance(project)
    externalStorageConfigurationManager.isEnabled = true
    val originalBuilder = MutableEntityStorage.create()
    loadProject(toConfigLocation(projectDir.toPath(), virtualFileManager), originalBuilder, originalBuilder, virtualFileManager,
                externalStorageConfigurationManager = externalStorageConfigurationManager)

    val fileInDirectorySourceNames = FileInDirectorySourceNames.from(originalBuilder)
    val builderForAnotherProject = MutableEntityStorage.create()
    loadProject(toConfigLocation(projectDir.toPath(), virtualFileManager), builderForAnotherProject, builderForAnotherProject,
                virtualFileManager,
                externalStorageConfigurationManager = externalStorageConfigurationManager,
                fileInDirectorySourceNames = fileInDirectorySourceNames)

    assertThat(originalBuilder.entities<ModuleEntity>().map {
      assertTrue(it.entitySource is JpsImportedEntitySource)
      it.entitySource
    }.toList())
      .containsAll(builderForAnotherProject.entities<ModuleEntity>().map { it.entitySource }.toList())
    assertThat(originalBuilder.entities(LibraryEntity::class.java).map {
      assertTrue(it.entitySource is JpsImportedEntitySource)
      it.entitySource
    }.toList())
      .containsAll(builderForAnotherProject.entities(LibraryEntity::class.java).map { it.entitySource }.toList())
    assertThat(originalBuilder.entities(FacetEntity::class.java).map {
      assertTrue(it.entitySource is JpsImportedEntitySource)
      it.entitySource
    }.toList())
      .containsAll(builderForAnotherProject.entities(FacetEntity::class.java).map { it.entitySource }.toList())
  }


  @Test
  fun `test project sdk is not found after sdk removed from jdk table`() {
    val jdkTableFile = PathManager.getOptionsDir().resolve("jdk.table.xml")
    val oldText = if (jdkTableFile.exists()) jdkTableFile.readText() else null
    try {
      if (!jdkTableFile.exists()) {
        jdkTableFile.createFile()
      }
      jdkTableFile.writeText(simpleJdkTable)
      PlatformTestUtil.withSystemProperty<Exception>("ide.tests.permit.global.workspace.model.serialization", "true") {
        JpsGlobalModelSynchronizerImpl.runWithGlobalEntitiesLoadingEnabled {
          runBlocking {
            val (projectDir, _) = copyProjectFiles(sampleDirBasedProjectFile)

            getInstanceEx().openProjectAsync(projectDir.toPath(), OpenProjectTaskBuilder().build())!!.useProject(save = true) { project ->
              val projectSdk = ProjectRootManager.getInstance(project).projectSdk
              assertThat(projectSdk).isNull()
            }
            GlobalWorkspaceModelCache.getInstance()!!.saveCacheNow()
            ApplicationManager.getApplication().serviceAsync<GlobalWorkspaceModelRegistry>().dropCaches() // drop WSM in memory

            getInstanceEx().openProjectAsync(projectDir.toPath(), OpenProjectTaskBuilder().build())!!.useProject(save = true) { project ->
              assertTrue(GlobalWorkspaceModel.getInstance(LocalEelMachine).loadedFromCache)
              assertThat(ProjectRootManager.getInstance(project).projectSdk).isNull()
              (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()
              assertThat(ProjectRootManager.getInstance(project).projectSdk).isNotNull()
            }
          }
        }
      }
    }
    finally {
      val projectJdkTable = ProjectJdkTable.getInstance()
      projectJdkTable.findJdk("1.6")?.let { sdk -> runWriteActionAndWait { projectJdkTable.removeJdk(sdk) } }
      if (oldText != null) {
        jdkTableFile.writeText(oldText)
      }
      else {
        jdkTableFile.delete()
      }
    }
  }


  private fun saveToCache(projectData: LoadedProjectData) {
    val storage = projectData.storage
    val serializer = getSerializerForProjectData(projectData)

    val cacheFile = tempDir.resolve("cache.data").createFile()
    WorkspaceModelCacheImpl.testCacheFile = cacheFile
    serializer.serializeCache(cacheFile, storage)
  }

  private suspend fun loadProject(projectDir: File): Project {
    val project = ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir.toPath(), OpenProjectTaskBuilder().build())!!
    Disposer.register(testDisposable, Disposable {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    })
    ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()
    return project
  }

  private fun waitAndAssert(timeout: Int, message: String, action: () -> Boolean) {
    val initial = System.currentTimeMillis()
    while (System.currentTimeMillis() - initial < timeout) {
      if (action()) return
    }
    fail(message)
  }

  private fun getSerializerForProjectData(projectData: LoadedProjectData): EntityStorageSerializer {
    val relativizer = getInstanceEx().openProject(projectData.projectDir.toPath(), OpenProjectTaskBuilder().build())!!.useProject { currentProject ->
      if (Registry.`is`("ide.workspace.model.store.relative.paths.in.cache", false)) createJpsProjectUrlRelativizer(currentProject) else null
    }
    return EntityStorageSerializerImpl(
      WorkspaceModelCacheSerializer.PluginAwareEntityTypesResolver,
      virtualFileManager,
      urlRelativizer = relativizer,
      ""
    )
  }

  companion object {
    private val testProjectBase = "platform/workspace/jps/tests/testData/serialization/loadingFromCache"
    private val dirBasedProject = "$testProjectBase/directoryBased"

    private fun projectFile(path: String): File {
      return File(PathManagerEx.getCommunityHomePath(), "$dirBasedProject/$path")
    }

    val simpleJdkTable = """<application>
  <component name="ProjectJdkTable">
    <jdk version="2">
      <name value="1.6" />
      <type value="JavaSDK" />
      <homePath value="/Library/Java/JavaVirtualMachines/jdk-1.6/Contents/Home" />
      <roots>
      </roots>
    </jdk>
  </component>
</application>"""
  }
}
