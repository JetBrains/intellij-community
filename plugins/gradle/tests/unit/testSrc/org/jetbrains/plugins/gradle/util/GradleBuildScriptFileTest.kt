// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.gradle.testFramework.annotations.AllGradleVersionsSource
import com.intellij.testFramework.junit5.TestApplication
import org.gradle.util.GradleVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.io.File

@TestApplication
@ParameterizedClass
@AllGradleVersionsSource
class GradleBuildScriptFileTest(gradleVersion: GradleVersion) {

  private val gradle by gradleImportingTestFixture(gradleVersion)

  @Test
  fun `test gradle build script source file`() {
    gradle.createSettingsFile("include 'project1', 'project2'")
    gradle.createProjectSubFile("project1/build.gradle")
    gradle.createProjectSubFile("project2/build.gradle.kts")
    gradle.importProject("")
    gradle.assertModules("project", "project.project1", "project.project2")

    assertModuleBuildScript("project", "build.gradle")
    assertModuleBuildScript("project.project1", "project1/build.gradle")
    assertModuleBuildScript("project.project2", "project2/build.gradle.kts")
  }

  private fun assertModuleBuildScript(moduleName: String, expectedRelativePath: String?) {
    val actualScriptFile = GradleUtil.getGradleBuildScriptSource(gradle.getModule(moduleName))
    if (expectedRelativePath == null) {
      assertNull(actualScriptFile)
    }
    else {
      val root = File(gradle.projectPath)
      val expected = File(root, expectedRelativePath).canonicalPath
      val actual = actualScriptFile?.toNioPath()?.toFile()?.canonicalPath
      assertEquals(expected, actual)
    }
  }
}