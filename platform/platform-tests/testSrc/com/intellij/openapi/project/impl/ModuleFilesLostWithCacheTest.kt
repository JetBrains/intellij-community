// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtilCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.useProjectAsync
import com.intellij.util.io.createDirectories
import com.intellij.workspaceModel.ide.ProjectSynchronizerUtil
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.time.Duration.Companion.minutes

private const val LIBRARY_NAME = "projectLibrary"

/**
 * IJPL-264315. The project has a model cache and no module file on disk.
 * `JpsProjectModelSynchronizer.hasNoSerializedJpsModules` is always `false` for IntelliJ IDEA, so the test sets another platform prefix.
 */
@TestApplication
class ModuleFilesLostWithCacheTest {
  @TempDir lateinit var tempDir: Path

  @TestDisposable lateinit var testDisposable: Disposable

  @BeforeEach fun setUp() {
    tempDir = tempDir.toRealPath()
    WorkspaceModelCacheImpl.forceEnableCaching(testDisposable)
  }

  @AfterEach fun cleanup() {
    val projects = ProjectUtilCore.getOpenProjects()
    if (projects.isNotEmpty()) {
      val message = "Leaked projects: ${projects.toList()}"
      projects.forEach(PlatformTestUtil::forceCloseProjectWithoutSaving)
      fail(message)
    }
  }

  @Test
  @SystemProperty(propertyKey = "idea.platform.prefix", propertyValue = "RustRover")
  fun moduleOfStartThatIgnoresCacheIsSavedToDisk(): Unit = timeoutRunBlocking(timeout = 3.minutes) {
    val projectDir = tempDir.resolve("corelibs").createDirectories()
    val ideaDir = projectDir.resolve(Project.DIRECTORY_STORE_FOLDER)
    val modulesXml = ideaDir.resolve("modules.xml")

    // The first start has no cache. It saves the module that the directory configurators create.
    openProject(projectDir, isNewProject = true).useProjectAsync(save = true) { project ->
      assertThat(ModuleManager.getInstance(project).modules).hasSize(1)
    }
    assertThat(modulesXml).exists()

    deleteModuleFiles(projectDir)

    // The cache holds the module and the disk holds none: the sync with the disk removes the module.
    openProject(projectDir).useProjectAsync(save = true) { project ->
      assertThat(loadedFromCache(project)).describedAs("the start with a cached module uses the cache").isTrue()
      ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()
      assertThat(ModuleManager.getInstance(project).modules).describedAs("modules after the sync with the disk").isEmpty()
    }

    // The cache and the disk hold no module: the start ignores the cache, and the directory configurators create the module again.
    openProject(projectDir).useProjectAsync(save = true) { project ->
      assertThat(loadedFromCache(project)).describedAs("the start without a module ignores the cache").isFalse()
      assertThat(ModuleManager.getInstance(project).modules).describedAs("modules of the start that ignores the cache").hasSize(1)
    }

    assertThat(modulesXml).describedAs("the start that ignores the cache saves its module to the disk").exists()

    openProject(projectDir).useProjectAsync(save = true) { project ->
      ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()
      assertThat(ModuleManager.getInstance(project).modules).describedAs("modules of the next start, after the sync with the disk").hasSize(1)
    }
  }

  @Test
  @SystemProperty(propertyKey = "idea.platform.prefix", propertyValue = "RustRover")
  fun projectLibraryChangeAtStartThatIgnoresCacheReachesModel(): Unit = timeoutRunBlocking(timeout = 3.minutes) {
    val projectDir = tempDir.resolve("withlibrary").createDirectories()
    val libraryXml = projectDir.resolve(Project.DIRECTORY_STORE_FOLDER).resolve("libraries").resolve("$LIBRARY_NAME.xml")
    val firstRoot = VfsUtilCore.pathToUrl(projectDir.resolve("first-root").createDirectories().toString())
    val secondRoot = VfsUtilCore.pathToUrl(projectDir.resolve("second-root").createDirectories().toString())

    // The first start has no cache. It saves the project library to the disk and to the cache.
    openProject(projectDir, isNewProject = true).useProjectAsync(save = true) { project ->
      edtWriteAction {
        val model = projectLibraryTable(project).createLibrary(LIBRARY_NAME).modifiableModel
        model.addRoot(firstRoot, OrderRootType.CLASSES)
        model.commit()
      }
    }
    assertThat(libraryXml).exists()

    deleteModuleFiles(projectDir)

    // The cache holds the module and the disk holds none: the sync with the disk removes the module.
    openProject(projectDir).useProjectAsync(save = true) { project ->
      ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()
      assertThat(ModuleManager.getInstance(project).modules).describedAs("modules after the sync with the disk").isEmpty()
    }

    // The cache and the disk hold no module: the start ignores the cache.
    openProject(projectDir).useProjectAsync(save = true) { project ->
      assertThat(loadedFromCache(project)).describedAs("the start without a module ignores the cache").isFalse()
      val library = projectLibraryTable(project).getLibraryByName(LIBRARY_NAME)
      assertThat(library).describedAs("the project library at the start that ignores the cache").isNotNull()
      edtWriteAction {
        val model = library!!.modifiableModel
        model.addRoot(secondRoot, OrderRootType.CLASSES)
        model.commit()
      }
      val entity = WorkspaceModel.getInstance(project).currentSnapshot.resolve(LibraryId(LIBRARY_NAME, LibraryTableId.ProjectLibraryTableId))
      assertThat(entity).describedAs("the library entity").isNotNull()
      assertThat(entity!!.roots.map { it.url.url }).describedAs("the roots of the library entity after the commit").contains(firstRoot, secondRoot)
    }
  }

  private fun projectLibraryTable(project: Project): LibraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)

  private fun deleteModuleFiles(projectDir: Path) {
    val ideaDir = projectDir.resolve(Project.DIRECTORY_STORE_FOLDER)
    ideaDir.resolve("modules.xml").deleteIfExists()
    (ideaDir.listDirectoryEntries() + projectDir.listDirectoryEntries())
      .filter { it.extension == "iml" }
      .forEach { it.deleteIfExists() }
    VfsUtil.markDirtyAndRefresh(false, true, true, projectDir)
  }

  private fun loadedFromCache(project: Project): Boolean = (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).loadedFromCache

  private suspend fun openProject(projectDir: Path, isNewProject: Boolean = false): Project {
    val project = ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, OpenProjectTask {
      forceOpenInNewFrame = true
      runConversionBeforeOpen = false
      showWelcomeScreen = false
      this.isNewProject = isNewProject
      useDefaultProjectAsTemplate = false
      runConfigurators = isNewProject
      projectRootDir = projectDir
    })
    return checkNotNull(project) { "The project $projectDir did not open" }
  }
}
