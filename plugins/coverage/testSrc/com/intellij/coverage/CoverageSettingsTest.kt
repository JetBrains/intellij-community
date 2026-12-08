// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class CoverageSettingsTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `test coverage settings are saved correctly`() {
    val defaultSettings = JavaCoverageOptionsProvider.State()
    assertSettings(defaultSettings)

    val settings = JavaCoverageOptionsProvider.getInstance(project)
    try {
      val otherSettings = JavaCoverageOptionsProvider.State().apply {
        myRunnerId = CoverageRunner.EP_NAME.extensionList.first { it.id != defaultSettings.myRunnerId }.id
        myBranchCoverage = !defaultSettings.myBranchCoverage
        myTestTracking = !defaultSettings.myTestTracking
        myTestModulesCoverage = !defaultSettings.myTestModulesCoverage
      }
      settings.loadState(otherSettings)
      assertSettings(otherSettings)
    } finally {
      // reset to default state
      settings.loadState(defaultSettings)
    }
    assertSettings(defaultSettings)
  }

  private fun assertSettings(expected: JavaCoverageOptionsProvider.State) {
    val settings = JavaCoverageOptionsProvider.getInstance(project)
    assertEquals(expected.myRunnerId, settings.coverageRunner?.id)
    assertEquals(expected.myBranchCoverage, settings.branchCoverage)
    assertEquals(expected.myTestTracking, settings.testTracking)
    assertEquals(expected.myTestModulesCoverage, settings.testModulesCoverage)
  }
}
