// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectWizard

import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndGet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks how [NewProjectWizard] seeds the Location field through [com.intellij.ide.util.projectWizard.WizardContext].
 */
@TestApplication
class NewProjectWizardLocationTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val tempDir by tempPathFixture()
  private val wizards by projectWizardFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    wizards.removeOtherSdks()
  }

  @Test
  fun testDefaultLocationSeedsProjectDirectory() {
    val location = Files.createTempDirectory(tempDir, "home")
    val wizard = createWizard(defaultPath = null, defaultLocation = location)

    val context = wizard.wizardContext
    assertTrue(context.isProjectFileDirectorySet)
    assertFalse(context.isProjectFileDirectorySetExplicitly)
    assertEquals(location.normalize(), context.projectDirectory)
    assertNull(context.projectName)
    assertTrue(context.isProjectLocationLocked)
  }

  @Test
  fun testDefaultPathWinsOverDefaultLocation() {
    val projectPath = Files.createTempDirectory(tempDir, "project")
    val location = Files.createTempDirectory(tempDir, "home")
    val wizard = createWizard(defaultPath = projectPath.toString(), defaultLocation = location)

    val context = wizard.wizardContext
    assertTrue(context.isProjectFileDirectorySetExplicitly)
    assertEquals(projectPath.normalize(), context.projectDirectory)
    assertEquals(projectPath.fileName.toString(), context.projectName)
    assertFalse(context.isProjectLocationLocked)
  }

  @Test
  fun testNoDefaultLocationKeepsSuggestedLocation() {
    val wizard = createWizard(defaultPath = null, defaultLocation = null)

    val context = wizard.wizardContext
    assertFalse(context.isProjectFileDirectorySet)
    assertNull(context.projectName)
    assertFalse(context.isProjectLocationLocked)
  }

  private fun createWizard(defaultPath: String?, defaultLocation: Path?): NewProjectWizard {
    return runInEdtAndGet {
      val wizard = NewProjectWizard(null, ModulesProvider.EMPTY_MODULES_PROVIDER, defaultPath, defaultLocation)
      wizards.setWizard(wizard)
      wizard
    }
  }
}
