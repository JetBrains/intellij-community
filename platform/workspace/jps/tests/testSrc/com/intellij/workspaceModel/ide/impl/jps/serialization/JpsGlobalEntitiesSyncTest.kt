// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.eel.provider.LocalEelMachine
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.SdkEntity
import com.intellij.platform.workspace.jps.entities.SdkRoot
import com.intellij.platform.workspace.jps.entities.SdkRootTypeId
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.GlobalLibraryTableBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.LegacyCustomLibraryEntitySource
import com.intellij.workspaceModel.ide.legacyBridge.findLibraryBridge
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

@TestApplication
class JpsGlobalEntitiesSyncTest {
  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun ensureAnnotationAndJavadocOrderRootTypes() {
    ensureAnnotationAndJavadocOrderRootTypes(testDisposable)
  }

  @Test
  fun `test project and global storage sdk sync`() {
    copyAndLoadGlobalEntities(originalFile = "sdk/loading", expectedFile = "sdk/sync", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable, ) { _, entitySource ->
      val sdkInfos = mutableListOf(SdkTestInfo("corretto-20", "Amazon Corretto version 20.0.2", "JavaSDK"),
                            SdkTestInfo("jbr-17", "java version \"17.0.7\"", "JavaSDK"))
      val sdkEntities = GlobalWorkspaceModel.getInstance(LocalEelMachine).currentSnapshot.entities(SdkEntity::class.java).toList()
      assertThat(sdkInfos).containsExactlyInAnyOrderElementsOf(sdkEntities.map { SdkTestInfo(it.name, it.version!!, it.type) })

      val loadedProjects = listOf(loadProject(), loadProject())
      // Check that global storage is the same after projects load
      checkSdkInStorages(sdkInfos, loadedProjects)

      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          GlobalWorkspaceModel.getInstance(LocalEelMachine).updateModel("Test update") { builder ->
            val sdkEntity = builder.entities(SdkEntity::class.java).first { it.name == "corretto-20" }
            val sdkNameToRemove = sdkEntity.name
            builder.removeEntity(sdkEntity)
            sdkInfos.removeIf { it.name == sdkNameToRemove }
          }
        }
      }
      // Check global entities in sync at project storage
      checkSdkInStorages(sdkInfos, loadedProjects)

      // Check global entities in sync after removing entity via project storage
      val project = loadedProjects.first()
      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          WorkspaceModel.getInstance(project).updateProjectModel("Test update") { builder ->
            val sdkEntity = builder.entities(SdkEntity::class.java).first { it.name == "jbr-17" }
            val sdkNameToRemove = sdkEntity.name
            builder.removeEntity(sdkEntity)
            sdkInfos.removeIf { it.name == sdkNameToRemove }
          }
        }
      }
      checkSdkInStorages(sdkInfos, loadedProjects)

      // Check global entities in sync after adding entity via project storage
      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          val virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
          WorkspaceModel.getInstance(project).updateProjectModel("Test update") { builder ->
            val projectSdkEntity = SdkEntity("oracle-1.8", "JavaSDK",
                                             listOf(SdkRoot(virtualFileManager.storeAndGet("/Library/Java/JavaVirtualMachines/oracle-1.8/Contents/Home!/java.base"), SdkRootTypeId("sourcePath"))),
                                             "", entitySource) {
              homePath = virtualFileManager.storeAndGet("/Library/Java/JavaVirtualMachines/oracle-1.8/Contents/Home")
              version = "1.8"
            }
            builder.addEntity(projectSdkEntity)
            sdkInfos.add(SdkTestInfo(projectSdkEntity.name, projectSdkEntity.version!!, projectSdkEntity.type))
          }
        }
      }
      checkSdkInStorages(sdkInfos, loadedProjects)
      ApplicationManager.getApplication().invokeAndWait {
        (ProjectManager.getInstance() as ProjectManagerEx).closeAndDisposeAllProjects(false)
      }
    }
  }

  private fun checkSdkInStorages(sdkInfos: List<SdkTestInfo>, loadedProjects: List<Project>) {
    val sdkBridges = ProjectJdkTable.getInstance().allJdks
    assertThat(sdkBridges.map { SdkTestInfo(it.name, it.versionString!!, it.sdkType.name) }).containsExactlyInAnyOrderElementsOf(sdkInfos)

    val globalWorkspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
    val globalVirtualFileUrlManager = globalWorkspaceModel.getVirtualFileUrlManager()

    val sdkEntities = globalWorkspaceModel.currentSnapshot.entities(SdkEntity::class.java).toList()
    assertThat(sdkInfos).containsExactlyInAnyOrderElementsOf(sdkEntities.map { SdkTestInfo(it.name, it.version!!, it.type) })

    loadedProjects.forEach { loadedProject ->
      val projectWorkspaceModel = WorkspaceModel.getInstance(loadedProject)
      val projectVirtualFileUrlManager = projectWorkspaceModel.getVirtualFileUrlManager()
      projectWorkspaceModel as WorkspaceModelImpl
      val projectSdkEntities = projectWorkspaceModel.currentSnapshot.entities(SdkEntity::class.java).toList()
      assertThat(sdkInfos).containsExactlyInAnyOrderElementsOf(projectSdkEntities.map { SdkTestInfo(it.name, it.version!!, it.type) })

      // Check VirtualFileUrls are from different managers but same url
      projectSdkEntities.forEach libsLoop@{ projectSdk ->
        val projectVfu = projectSdk.roots[0].url
        val globalVfu = sdkEntities.find { it.name == projectSdk.name }!!.roots[0].url

        assertEquals(globalVfu.url, projectVfu.url)
        assertSame(projectVfu, projectVirtualFileUrlManager.storeAndGet(projectVfu.url))
        assertSame(globalVfu, globalVirtualFileUrlManager.storeAndGet(globalVfu.url))
        assertNotSame(globalVfu, projectVfu)
      }
    }
  }

  @Test
  fun `test project and global storage library sync`() {
    copyAndLoadGlobalEntities(originalFile = "libraries/loading", expectedFile = "libraries/sync", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable) { entitySource, _ ->
      val projectLibrariesNames = mutableListOf("spring", "junit", "kotlin")
      val globalLibrariesNames = mutableListOf("aws.s3", "org.maven.common", "com.google.plugin", "org.microsoft")

      val globalLibraryEntities = GlobalWorkspaceModel.getInstance(LocalEelMachine).currentSnapshot.entities(LibraryEntity::class.java).toList()
      assertThat(globalLibrariesNames).containsExactlyInAnyOrderElementsOf(globalLibraryEntities.map { it.name })

      val loadedProjects = listOf(loadProject(), loadProject())
      // Check that global storage is the same after projects load
      checkLibrariesInStorages(globalLibrariesNames, projectLibrariesNames, loadedProjects)

      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          GlobalWorkspaceModel.getInstance(LocalEelMachine).updateModel("Test update") { builder ->
            val libraryEntity = builder.entities(LibraryEntity::class.java).first{ it.name == "aws.s3" }
            val libraryNameToRemove = libraryEntity.name
            builder.removeEntity(libraryEntity)
            globalLibrariesNames.remove(libraryNameToRemove)
          }
        }
      }
      // Check global entities in sync at project storage
      checkLibrariesInStorages(globalLibrariesNames, projectLibrariesNames, loadedProjects)

      // Check global entities in sync after project storage update
      val project = loadedProjects.first()
      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          val workspaceModel = WorkspaceModel.getInstance(project)
          val virtualFileManager = workspaceModel.getVirtualFileUrlManager()
          workspaceModel.updateProjectModel("Test update") { builder ->
            val libraryEntity = builder.entities(LibraryEntity::class.java).first { it.name == "com.google.plugin" }
            val libraryNameToRemove = libraryEntity.name
            builder.removeEntity(libraryEntity)
            globalLibrariesNames.remove(libraryNameToRemove)

            val gradleLibraryEntity = LibraryEntity("com.gradle",
                                                    LibraryTableId.GlobalLibraryTableId(LibraryTablesRegistrar.APPLICATION_LEVEL),
                                                    listOf(
                                                      LibraryRoot(virtualFileManager.storeAndGet("/a/b/one.txt"), LibraryRootTypeId.SOURCES)),
                                                    entitySource)
            builder.addEntity(gradleLibraryEntity)
            globalLibrariesNames.add(gradleLibraryEntity.name)
          }
        }
      }
      checkLibrariesInStorages(globalLibrariesNames, projectLibrariesNames, loadedProjects)
      ApplicationManager.getApplication().invokeAndWait {
        (ProjectManager.getInstance() as ProjectManagerEx).closeAndDisposeAllProjects(false)
      }
    }
  }

  private fun checkLibrariesInStorages(globalLibrariesNames: List<String>,
                                       projectLibrariesNames: List<String>,
                                       loadedProjects: List<Project>) {
    val libraryTable = LibraryTablesRegistrar.getInstance().libraryTable
    libraryTable as GlobalLibraryTableBridgeImpl
    val libraryBridges = libraryTable.libraries
    assertThat(globalLibrariesNames).containsExactlyInAnyOrderElementsOf(libraryBridges.map { it.name })

    val globalWorkspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
    val globalVirtualFileUrlManager = globalWorkspaceModel.getVirtualFileUrlManager()

    val globalLibraryEntities = globalWorkspaceModel.currentSnapshot.entities(LibraryEntity::class.java).associateBy { it.name }
    assertThat(globalLibrariesNames).containsExactlyInAnyOrderElementsOf(globalLibraryEntities.keys)

    loadedProjects.forEach { loadedProject ->
      val projectWorkspaceModel = WorkspaceModel.getInstance(loadedProject)
      val projectVirtualFileUrlManager = projectWorkspaceModel.getVirtualFileUrlManager()
      projectWorkspaceModel as WorkspaceModelImpl
      val projectLibraryEntities = projectWorkspaceModel.currentSnapshot.entities(LibraryEntity::class.java).toList()
      assertThat(projectLibrariesNames + globalLibrariesNames).containsExactlyInAnyOrderElementsOf(projectLibraryEntities.map { it.name })

      // Check VirtualFileUrls are from different managers but same url
      projectLibraryEntities.forEach libsLoop@{ projectLibrary ->
        if (!globalLibrariesNames.contains(projectLibrary.name)) return@libsLoop
        val projectVfu = projectLibrary.roots[0].url
        val globalVfu = globalLibraryEntities[projectLibrary.name]!!.roots[0].url

        assertEquals(globalVfu.url, projectVfu.url)
        assertSame(projectVfu, projectVirtualFileUrlManager.storeAndGet(projectVfu.url))
        assertSame(globalVfu, globalVirtualFileUrlManager.storeAndGet(globalVfu.url))
        assertNotSame(globalVfu, projectVfu)
      }
    }
  }

  @Test
  fun `test project loading with a library of an unregistered custom table`() {
    val level = "unregistered_level"
    val libraryName = "orphan"
    val globalWorkspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
    ApplicationManager.getApplication().invokeAndWait {
      runWriteAction {
        globalWorkspaceModel.updateModel("Add a library of an unregistered custom table") { builder ->
          builder.addEntity(LibraryEntity(libraryName, LibraryTableId.GlobalLibraryTableId(level), emptyList(),
                                          LegacyCustomLibraryEntitySource(level)))
        }
      }
    }
    try {
      val project = loadProject()
      val projectSnapshot = WorkspaceModel.getInstance(project).currentSnapshot
      val projectLibrary = projectSnapshot.entities(LibraryEntity::class.java).single { it.name == libraryName }
      assertNull(projectLibrary.findLibraryBridge(projectSnapshot))
    }
    finally {
      ApplicationManager.getApplication().invokeAndWait {
        (ProjectManager.getInstance() as ProjectManagerEx).closeAndDisposeAllProjects(false)
        runWriteAction {
          globalWorkspaceModel.updateModel("Remove the library of an unregistered custom table") { builder ->
            builder.entities(LibraryEntity::class.java).filter { it.name == libraryName }.toList().forEach { builder.removeEntity(it) }
          }
        }
      }
    }
  }

  @Test
  fun `test global state to apply to a project follows the global entities`() {
    val testDir = Files.createTempDirectory(tempDir, "").toFile()
    copyAndLoadGlobalEntities(testDir = testDir, parentDisposable = testDisposable) { libraryEntitySource, _ ->
      val globalWorkspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      val projectWorkspaceModel = WorkspaceModel.getInstance(loadProject())
      // neither the global model nor the project has a global library or SDK
      assertThat(globalWorkspaceModel.hasStateToApplyToProject(projectWorkspaceModel)).isFalse()

      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          globalWorkspaceModel.updateModel("Add a global library") { builder ->
            val tableId = LibraryTableId.GlobalLibraryTableId("application")
            builder.addEntity(LibraryEntity("global", tableId, emptyList(), libraryEntitySource))
          }
        }
      }
      assertThat(globalWorkspaceModel.hasStateToApplyToProject(projectWorkspaceModel)).isTrue()

      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          globalWorkspaceModel.updateModel("Remove the global library") { builder ->
            builder.entities(LibraryEntity::class.java).filter { it.name == "global" }.toList().forEach { builder.removeEntity(it) }
          }
        }
      }
      // the removal reached the project, so both sides are empty again
      assertThat(globalWorkspaceModel.hasStateToApplyToProject(projectWorkspaceModel)).isFalse()

      ApplicationManager.getApplication().invokeAndWait {
        (ProjectManager.getInstance() as ProjectManagerEx).closeAndDisposeAllProjects(false)
      }
    }
  }

  @Test
  fun `test a stale global library in a project requires synchronization`() {
    copyAndLoadGlobalEntities(testDir = Files.createTempDirectory(tempDir, "").toFile(), parentDisposable = testDisposable) { libraryEntitySource, _ ->
      val globalWorkspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      val project = loadProject()
      val projectWorkspaceModel = WorkspaceModel.getInstance(project) as WorkspaceModelImpl
      // a silent update sends no event, so the library stays in the project only, as after a load from the project cache
      projectWorkspaceModel.updateProjectModelSilent("Add a stale global library") { builder ->
        val tableId = LibraryTableId.GlobalLibraryTableId(LibraryTablesRegistrar.APPLICATION_LEVEL)
        builder.addEntity(LibraryEntity("stale", tableId, emptyList(), libraryEntitySource))
      }
      assertThat(globalWorkspaceModel.currentSnapshot.entities(LibraryEntity::class.java).toList()).isEmpty()
      assertThat(globalWorkspaceModel.hasStateToApplyToProject(projectWorkspaceModel)).isTrue()

      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          globalWorkspaceModel.applyStateToProject(project)
        }
      }
      assertThat(projectWorkspaceModel.currentSnapshot.entities(LibraryEntity::class.java).map { it.name }.toList()).doesNotContain("stale")
      assertThat(globalWorkspaceModel.hasStateToApplyToProject(projectWorkspaceModel)).isFalse()

      ApplicationManager.getApplication().invokeAndWait {
        (ProjectManager.getInstance() as ProjectManagerEx).closeAndDisposeAllProjects(false)
      }
    }
  }

  private fun loadProject(): Project {
    val tmpFolder = Files.createTempDirectory(tempDir, "").toFile()
    val projectDir = File(PathManagerEx.getCommunityHomePath(),
                          "platform/workspace/jps/tests/testData/serialization/moduleTestProperties")
    FileUtil.copyDir(projectDir, tmpFolder)
    return PlatformTestUtil.loadAndOpenProject(tmpFolder.toPath(), testDisposable)
  }

  data class SdkTestInfo(val name: String, val version: String, val type: String)
}