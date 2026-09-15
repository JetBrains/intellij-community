// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createFile
import com.intellij.util.io.createParentDirectories
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.service.project.GradleAutoImportAware
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Verifies that the Gradle auto-reload layer knows the XDL build scripts.
 *
 * IDEA reloads a build only when [GradleAutoImportAware] reports the changed file as a Gradle build script, and
 * only when the auto-reload collector watches that file. An unknown extension makes IDEA ignore every edit to an
 * XDL script.
 */
@TestApplication
class GradleXdlScriptRecognitionTest {

  private val project by projectFixture()

  private val rootPath by tempPathFixture()

  @Test
  fun `test an edit to an XDL settings script affects the linked build`() {
    val buildRoot = createXdlBuildRoot()
    linkProject(buildRoot)

    assertAffectedBuild(buildRoot, buildRoot.resolve(GradleConstants.XDL_SETTINGS_FILE_NAME))
  }

  @Test
  fun `test an edit to an XDL build script affects the linked build`() {
    val buildRoot = createXdlBuildRoot()
    linkProject(buildRoot)

    assertAffectedBuild(buildRoot, buildRoot.resolve(GradleConstants.XDL_SCRIPT_NAME))
  }

  @Test
  fun `test an edit to a file that is not a build script affects no build`() {
    val buildRoot = createXdlBuildRoot()
    linkProject(buildRoot)

    val readme = buildRoot.resolve("README.md")
    assertThat(GradleAutoImportAware().getAffectedExternalProjectPath(readme.toCanonicalPath(), project)).isNull()
  }

  @Test
  fun `test the auto-reload collector watches the XDL scripts`() {
    val buildRoot = createXdlBuildRoot()
    val projectSettings = gradleProjectSettings(buildRoot)

    val settingsFiles = GradleAutoImportAware.GradleScriptCollector().collectSettingsFiles(project, projectSettings)

    assertThat(settingsFiles).containsExactlyInAnyOrder(
      buildRoot.resolve(GradleConstants.XDL_SETTINGS_FILE_NAME),
      buildRoot.resolve(GradleConstants.XDL_SCRIPT_NAME),
    )
  }

  /** Creates a build that uses XDL only. The `README.md` file is the control for every assertion. */
  private fun createXdlBuildRoot(): Path {
    val buildRoot = rootPath.resolve("xdl-build")
    buildRoot.resolve(GradleConstants.XDL_SETTINGS_FILE_NAME).createParentDirectories().createFile()
    buildRoot.resolve(GradleConstants.XDL_SCRIPT_NAME).createFile()
    buildRoot.resolve("README.md").createFile()
    return buildRoot
  }

  private fun gradleProjectSettings(buildRoot: Path): GradleProjectSettings =
    GradleProjectSettings().apply {
      externalProjectPath = buildRoot.toCanonicalPath()
      setModules(setOf(buildRoot.toCanonicalPath()))
    }

  private fun linkProject(buildRoot: Path) {
    GradleSettings.getInstance(project).linkProject(gradleProjectSettings(buildRoot))
  }

  private fun assertAffectedBuild(expectedBuildRoot: Path, changedFile: Path) {
    val affectedBuildRoot = GradleAutoImportAware().getAffectedExternalProjectPath(changedFile.toCanonicalPath(), project)
    assertThat(affectedBuildRoot).isEqualTo(expectedBuildRoot.toCanonicalPath())
  }
}
