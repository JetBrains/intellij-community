// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.gradle.testFramework.fixtures.GradleTestFixture
import com.intellij.gradle.testFramework.fixtures.gradleFixture
import com.intellij.gradle.testFramework.util.createGradleWrapper
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions
import com.intellij.testFramework.closeProjectAsync
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.gradle.util.GradleVersion
import org.junit.jupiter.api.Assertions.assertNotNull
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * Creates a Gradle project in the `project` directory of a temporary directory and imports it with the [gradleVersion] Gradle.
 *
 * Each test gets a new project, because a test writes the build files to the project directory.
 * The project closes after the test.
 */
fun gradleImportingTestFixture(gradleVersion: GradleVersion): TestFixture<GradleImportingTestFixture> = testFixture {
  val testRoot = tempPathFixture().init()
  val gradle = gradleFixture(gradleVersion).init()
  val fixture = GradleImportingTestFixture(gradle, testRoot.resolve("project"))
  initialized(fixture) {
    fixture.closeProject()
  }
}

class GradleImportingTestFixture(private val gradle: GradleTestFixture, private val projectNioPath: Path) {

  private var _project: Project? = null

  val project: Project
    get() = checkNotNull(_project) { "Import the project with importProject first" }

  val projectRoot: VirtualFile by lazy {
    projectNioPath.createDirectories()
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectNioPath))
  }

  val projectPath: String
    get() = projectRoot.path

  @JvmOverloads
  fun createProjectSubFile(relativePath: String, content: String = ""): VirtualFile {
    val path = projectNioPath.resolve(relativePath)
    path.createParentDirectories()
    path.writeText(content)
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
  }

  fun createSettingsFile(content: String): VirtualFile {
    return createProjectSubFile("settings.gradle", content)
  }

  fun importProject(config: String) {
    createProjectSubFile("build.gradle", config)
    projectNioPath.createGradleWrapper(gradle.gradleVersion)
    _project = timeoutRunBlocking(timeout = 10.minutes) {
      gradle.openProject(projectNioPath)
    }
  }

  fun getModule(name: String): Module {
    val module = timeoutRunBlocking {
      readAction { ModuleManager.getInstance(project).findModuleByName(name) }
    }
    assertNotNull(module) { "Module $name not found" }
    return module!!
  }

  fun assertModules(vararg expectedNames: String) {
    ModuleAssertions.assertModules(project, *expectedNames)
  }

  internal suspend fun closeProject() {
    val project = _project ?: return
    _project = null
    project.closeProjectAsync()
  }
}