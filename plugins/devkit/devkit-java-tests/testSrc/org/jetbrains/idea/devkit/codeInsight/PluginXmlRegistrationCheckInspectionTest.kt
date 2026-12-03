// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.codeInsight

import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil
import org.jetbrains.idea.devkit.inspections.pluginXmlRegistrationCheckFixture
import org.junit.jupiter.api.Test

@TestApplication
class PluginXmlRegistrationCheckInspectionTest {
  private val registrationCheck by pluginXmlRegistrationCheckFixture(
    PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/pluginXmlRegistrationCheck", "java")

  @Test
  fun testRegistrationCheck() {
    registrationCheck.doTestRegistrationCheck()
  }

  @Test
  fun testRegistrationCheckWithDependencyDescriptorInSingleFileResourceRoot() {
    registrationCheck.doTestRegistrationCheck(dependencyDescriptorInSingleFileRoot = true)
  }

  @Test
  fun testRegistrationCheckWithModuleSetInAnotherProjectProfile() {
    registrationCheck.doTestRegistrationCheck(moduleSetInAnotherProfile = true)
  }
}
