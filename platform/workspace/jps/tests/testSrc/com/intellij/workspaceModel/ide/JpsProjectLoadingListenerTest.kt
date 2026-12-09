// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.storage.EntityStorageSerializer
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.workspaceModel.ide.impl.JpsProjectLoadingManagerImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheSerializer
import com.intellij.workspaceModel.ide.impl.jps.serialization.LoadedProjectData
import com.intellij.workspaceModel.ide.impl.jps.serialization.copyAndLoadProject
import kotlinx.coroutines.runBlocking
import org.apache.commons.lang3.RandomStringUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import java.nio.file.Files

@TestApplication
class JpsProjectLoadingListenerTest {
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
  fun `test executing delayed task`() {
    val projectData = prepareProject()

    var listenerCalled = false
    ApplicationManager.getApplication().messageBus.connect().subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
      override fun projectOpened(project: Project) {
        JpsProjectLoadingManager.getInstance(project).jpsProjectLoaded {
          listenerCalled = true
        }
      }
    })

    runBlocking {
      loadProject(projectData.projectDir)
    }

    waitAndAssert(1_000, "Listener isn't called") {
      listenerCalled
    }
  }

  @Test
  fun `test listener right after project is loaded`() {
    val projectData = prepareProject()

    val project = runBlocking { loadProject(projectData.projectDir) }
    waitAndAssert(1_000, "Project is not loaded") {
      (JpsProjectLoadingManager.getInstance(project) as JpsProjectLoadingManagerImpl).isProjectLoaded()
    }

    var listenerCalled = false
    JpsProjectLoadingManager.getInstance(project).jpsProjectLoaded {
      listenerCalled = true
    }
    assertTrue(listenerCalled)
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

  private suspend fun loadProject(projectDir: File): Project {
    val project = PlatformTestUtil.loadAndOpenProject(projectDir.toPath(), testDisposable)
    Disposer.register(testDisposable, Disposable {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    })
    ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()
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

    private fun waitAndAssert(timeout: Int, message: String, action: () -> Boolean) {
      val initial = System.currentTimeMillis()
      while (System.currentTimeMillis() - initial < timeout) {
        if (action()) return
      }
      fail(message)
    }
  }
}