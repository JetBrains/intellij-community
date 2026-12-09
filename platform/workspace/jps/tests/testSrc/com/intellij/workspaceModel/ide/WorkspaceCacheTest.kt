// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelCache
import com.intellij.platform.workspace.jps.entities.ProjectStoreDirectoryEntity
import com.intellij.platform.workspace.storage.EntityStorageSerializer
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.OpenProjectTaskBuilder
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.useProject
import com.intellij.workspaceModel.ide.impl.WorkspaceEntityLifecycleSupporterUtils
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheSerializer
import com.intellij.workspaceModel.ide.impl.jps.serialization.LoadedProjectData
import com.intellij.workspaceModel.ide.impl.jps.serialization.copyAndLoadProject
import kotlinx.coroutines.runBlocking
import org.apache.commons.lang3.RandomStringUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.exists

@TestApplication
class WorkspaceCacheTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var testDisposable: Disposable

  private lateinit var virtualFileManager: VirtualFileUrlManager
  private lateinit var serializer: EntityStorageSerializer

  @BeforeEach
  fun setUp() {
    WorkspaceModelCacheImpl.forceEnableCaching(testDisposable)
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    serializer = EntityStorageSerializerImpl(WorkspaceModelCacheSerializer.PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")
  }

  @AfterEach
  fun tearDown() {
    WorkspaceModelCacheImpl.testCacheFile = null
  }

  @Test
  fun `save non-persistent modules`() {
    val projectData = prepareProject()

    val initialModulesSize = ProjectUtil.openOrImport(projectData.projectDir.toPath(), OpenProjectTaskBuilder().build())!!.useProject { project ->
      val initialModulesSize = ModuleManager.getInstance(project).modules.size
      ApplicationManager.getApplication().invokeAndWait {
        ApplicationManager.getApplication().runWriteAction {
          ModuleManager.getInstance(project).newNonPersistentModule("Non", "Non")
        }
      }

      WorkspaceModelCache.getInstance(project)?.saveCacheNow()
      initialModulesSize
    }

    val project2 = loadProject(projectData.projectDir)

    val modules = ModuleManager.getInstance(project2).modules
    assertEquals(initialModulesSize, modules.size)
  }

  @Test
  fun `save a readable cache for a directory-based project`() {
    val project = loadProject(prepareProject().projectDir)
    val cache = checkNotNull(WorkspaceModelCache.getInstance(project))

    cache.saveCacheNow()

    assertNotNull(cache.loadCache(), "The workspace model cache must be readable after saving")
  }

  @Test
  fun `save the project store directory in the cache`() {
    val project = loadProject(prepareProject().projectDir)
    val cache = checkNotNull(WorkspaceModelCache.getInstance(project))
    runBlocking {
      WorkspaceEntityLifecycleSupporterUtils.ensureAllEntitiesInWorkspaceAreAsProvidersDefined(project)
    }
    val directory = WorkspaceModel.getInstance(project).currentSnapshot.entities<ProjectStoreDirectoryEntity>().single()

    cache.saveCacheNow()

    val cachedDirectory = checkNotNull(cache.loadCache()).entities<ProjectStoreDirectoryEntity>().single()
    assertEquals(directory.url.url, cachedDirectory.url.url)
    assertEquals(directory.entitySource, cachedDirectory.entitySource)
  }

  @Test
  fun `save cache for unloaded modules`() {
    val project = loadProject(prepareProject().projectDir)
    val cache = WorkspaceModelCache.getInstance(project) as WorkspaceModelCacheImpl
    cache.saveCacheNow()
    assertFalse(cache.getUnloadedEntitiesCacheFilePath().exists(),
                "Cache for unloaded entities must not be created if no entities are unloaded")

    runBlocking {
      ModuleManager.getInstance(project).setUnloadedModules(listOf("newModule"))
    }

    cache.saveCacheNow()
    assertTrue(cache.getUnloadedEntitiesCacheFilePath().exists())
  }

  private fun prepareProject(): LoadedProjectData {
    val projectFile = projectFile("moduleAdded/after")
    val projectData = copyAndLoadProject(projectFile, virtualFileManager)
    val storage = projectData.storage

    val cacheFile = projectData.projectDir.resolve(cacheFileName()).toPath()
    Files.createFile(cacheFile)
    WorkspaceModelCacheImpl.testCacheFile = cacheFile

    serializer.serializeCache(cacheFile, storage)
    return projectData
  }

  private fun loadProject(projectDir: File): Project {
    val project = PlatformTestUtil.loadAndOpenProject(projectDir.toPath(), testDisposable)
    Disposer.register(testDisposable, Disposable {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    })
    return project
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private val testProjectBase = "platform/workspace/jps/tests/testData/serialization/loadingFromCache"
    private val dirBasedProject = "$testProjectBase/directoryBased"

    private fun projectFile(path: String): File {
      return File(PathManagerEx.getCommunityHomePath(), "$dirBasedProject/$path")
    }

    private fun cacheFileName(): String {
      return "test_caching_" + RandomStringUtils.randomAlphabetic(5) + ".data"
    }
  }
}
