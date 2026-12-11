// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.settings

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.plugins.gradle.service.settings.IdeaGradleSystemSettingsControlBuilder
import org.jetbrains.plugins.gradle.settings.TestRunner.GRADLE
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class GradleSettingsTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myProject get() = projectFixture.get()
  private lateinit var gradleProjectSettings: GradleProjectSettings

  @BeforeEach
  fun setUp() {
    gradleProjectSettings = GradleProjectSettings().apply { externalProjectPath = myProject.basePath }
    GradleSettings.getInstance(myProject).linkProject(gradleProjectSettings)
  }

  @AfterEach
  fun tearDown() {
    if (::gradleProjectSettings.isInitialized) {
      GradleSettings.getInstance(myProject).unlinkExternalProject(gradleProjectSettings.externalProjectPath)
    }
  }

  @Test
  fun `test delegation settings default configuration`() {
    // check test runner defaults
    assertEquals(GRADLE, gradleProjectSettings.testRunner)
    assertEquals(GRADLE, GradleProjectSettings.getTestRunner(myProject,
                                                             gradleProjectSettings.externalProjectPath))

    // check build/run defaults
    assertTrue(gradleProjectSettings.delegatedBuild)
    assertTrue(GradleProjectSettings.isDelegatedBuildEnabled(myProject,
                                                             gradleProjectSettings.externalProjectPath))
  }

  @Test
  fun `test VMOptions writing to gradle properties`() {
    // non existing org.gradle.jvmargs
    assertMigratedVMOption("", "", "org.gradle.jvmargs=\n")
    assertMigratedVMOption("", "-x", "org.gradle.jvmargs=-x\n")
    assertMigratedVMOption("foo=1", "-x", "foo=1\norg.gradle.jvmargs=-x\n")
    assertMigratedVMOption("foo=1\n", "-x", "foo=1\norg.gradle.jvmargs=-x\n")

    // matched existing org.gradle.jvmargs
    assertMigratedVMOption("org.gradle.jvmargs=\n", "-x", "org.gradle.jvmargs=-x\n")
    assertMigratedVMOption("org.gradle.jvmargs=original\n", "-x", "org.gradle.jvmargs=-x\n")
    assertMigratedVMOption("org.gradle.jvmargs:original\n", "-x", "org.gradle.jvmargs:-x\n")
    assertMigratedVMOption(" \"org.gradle.jvmargs\" : original\n", "-x", " \"org.gradle.jvmargs\" :-x\n")
    assertMigratedVMOption("#comment\norg.gradle.jvmargs:original\n", "-x", "#comment\norg.gradle.jvmargs:-x\n")
    assertMigratedVMOption("foo=1\norg.gradle.jvmargs:original\nbar=1", "-x", "foo=1\norg.gradle.jvmargs:-x\nbar=1")

    // escaping
    assertMigratedVMOption("org.gradle.jvmargs=\n", "foo\\bar#baz", "org.gradle.jvmargs=foo\\\\bar\\#baz\n")
    // multiline
    assertMigratedVMOption("foo=1\norg.gradle.jvmargs=original\nbar=2",
                           "-x\n -y", "foo=1\norg.gradle.jvmargs=-x\\n -y\nbar=2")
    assertMigratedVMOption("foo=1\norg.gradle.jvmargs=original\\\nsecond line\\\nthird line\nbar=2",
                           "-x", "foo=1\norg.gradle.jvmargs=-x\nbar=2")

    // unmatched existing org.gradle.jvmargs
    assertMigratedVMOption(" \" org.gradle.jvmargs \"=original\n", "-x",
                           " \" org.gradle.jvmargs \"=original\norg.gradle.jvmargs=-x\n")
    assertMigratedVMOption("#org.gradle.jvmargs=original\n", "-x",
                           "#org.gradle.jvmargs=original\norg.gradle.jvmargs=-x\n")
  }

  private fun assertMigratedVMOption(original: String, vmOptions: String, expected: String) {
    assertEquals(expected, IdeaGradleSystemSettingsControlBuilder.updateVMOptions(original, vmOptions))
  }
}
