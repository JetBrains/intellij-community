// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl

import com.intellij.diagnostic.LoadingState
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtilCore
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.platform.PROJECT_LOADED_FROM_CACHE_BUT_HAS_NO_MODULES
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.isProjectOpenWithoutModule
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.useProject
import com.intellij.util.io.createDirectories
import com.intellij.workspaceModel.ide.ProjectRootEntity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BiConsumer
import kotlin.io.path.writeText

private const val REGISTRY_KEY = "ide.project.open.without.module"

@TestApplication
class OpenProjectWithoutModuleTest {
  @TempDir lateinit var tempDir: Path

  @BeforeEach fun setUp() {
    tempDir = tempDir.toRealPath()
  }

  @AfterEach fun cleanup() {
    val projects = ProjectUtilCore.getOpenProjects()
    if (projects.isNotEmpty()) {
      val message = "Leaked projects: ${projects.toList()}"
      projects.forEach(PlatformTestUtil::forceCloseProjectWithoutSaving)
      fail(message)
    }
  }

  @Test @RegistryKey(key = REGISTRY_KEY, value = "true") fun openWithoutModuleKeepsZeroModulesAndRegistersProjectRoot() {
    val projectDir = tempDir.resolve("without-module").createDirectories()
    openProject(projectDir) { project ->
      assertThat(ModuleManager.getInstance(project).modules).isEmpty()
      val workspaceModel = WorkspaceModel.getInstance(project)
      val expectedRoot = projectDir.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
      val roots = workspaceModel.currentSnapshot.entities(ProjectRootEntity::class.java).map { it.root }.toList()
      assertThat(roots).containsExactly(expectedRoot)
    }
  }

  @Test @RegistryKey(key = REGISTRY_KEY, value = "true") fun reopenWithoutModuleKeepsZeroModules() {
    val projectDir = tempDir.resolve("reopen-without-module").createDirectories()
    openProject(projectDir) { project ->
      assertThat(ModuleManager.getInstance(project).modules).isEmpty()
    }

    val reopened = runBlocking {
      ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, OpenProjectTask {
        forceOpenInNewFrame = true
        runConversionBeforeOpen = false
        showWelcomeScreen = false
        runConfigurators = true
        projectRootDir = projectDir
        beforeOpenTasks = listOf { project ->
          project.putUserData(PROJECT_LOADED_FROM_CACHE_BUT_HAS_NO_MODULES, true)
          true
        }
      })
    }
    assertThat(reopened).isNotNull()
    reopened!!.useProject { project ->
      assertThat(ModuleManager.getInstance(project).modules).isEmpty()
    }
  }

  @Test fun openWithDefaultRegistryValueCreatesModule() {
    val projectDir = tempDir.resolve("with-module").createDirectories()
    openProject(projectDir) { project ->
      assertThat(ModuleManager.getInstance(project).modules).hasSize(1)
    }
  }

  @Test @RegistryKey(key = REGISTRY_KEY, value = "true") fun openWithoutModuleIgnoresModuleFilesInStore() {
    val projectDir = tempDir.resolve("legacy-store").createDirectories()
    writeLegacyModuleFiles(projectDir)
    openProject(projectDir, isNewProject = false) { project ->
      assertThat(ModuleManager.getInstance(project).modules).isEmpty()
    }
  }

  @Test fun openWithDefaultRegistryValueLoadsModuleFromStore() {
    val projectDir = tempDir.resolve("legacy-store-default").createDirectories()
    writeLegacyModuleFiles(projectDir)
    openProject(projectDir, isNewProject = false) { project ->
      val modules = ModuleManager.getInstance(project).modules
      assertThat(modules).hasSize(1)
      assertThat(modules.single().name).isEqualTo("legacy")
    }
  }

  /** An external open command can arrive before [LoadingState.COMPONENTS_LOADED]. */
  @Test @RegistryKey(key = REGISTRY_KEY, value = "true") fun registryKeyIsReadBeforeComponentsAreLoaded() {
    val errors = CopyOnWriteArrayList<Throwable>()
    val oldErrorHandler = LoadingState.errorHandler
    LoadingState.errorHandler = null
    LoadingState.setCurrentState(LoadingState.CONFIGURATION_STORE_INITIALIZED)
    try {
      LoadingState.setStrictMode()
      LoadingState.errorHandler = BiConsumer { _, throwable ->
        // the application is shared, so skip the errors of its background activities
        if (throwable.stackTrace.any { it.methodName == "isProjectOpenWithoutModule" }) {
          errors.add(throwable)
        }
      }
      assertThat(runBlocking { isProjectOpenWithoutModule() }).isTrue()
    }
    finally {
      LoadingState.setCurrentState(LoadingState.PROJECT_OPENED)
      LoadingState.errorHandler = oldErrorHandler
    }
    assertThat(errors).isEmpty()
  }

  private fun writeLegacyModuleFiles(projectDir: Path) {
    val ideaDir = projectDir.resolve(".idea").createDirectories()
    ideaDir.resolve("modules.xml").writeText($$"""
      <?xml version="1.0" encoding="UTF-8"?>
      <project version="4">
        <component name="ProjectModuleManager">
          <modules>
            <module fileurl="file://$PROJECT_DIR$/.idea/legacy.iml" filepath="$PROJECT_DIR$/.idea/legacy.iml" />
          </modules>
        </component>
      </project>""".trimIndent())
    ideaDir.resolve("legacy.iml").writeText($$"""
      <?xml version="1.0" encoding="UTF-8"?>
      <module type="EMPTY_MODULE" version="4">
        <component name="NewModuleRootManager">
          <content url="file://$MODULE_DIR$/.." />
        </component>
      </module>""".trimIndent())
  }

  private fun openProject(projectDir: Path, isNewProject: Boolean = true, checks: (Project) -> Unit) {
    val project = runBlocking {
      ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, OpenProjectTask {
        forceOpenInNewFrame = true
        runConversionBeforeOpen = false
        showWelcomeScreen = false
        this.isNewProject = isNewProject
        useDefaultProjectAsTemplate = false
        runConfigurators = true
        projectRootDir = projectDir
      })
    }
    assertThat(project).isNotNull()
    project!!.useProject(action = checks)
  }
}
