// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.codeInsight

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.PluginPathManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.pluginXmlRegistrationCheckFixture
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.junit.jupiter.api.Test

/**
 * The Kotlin counterpart of `org.jetbrains.idea.devkit.codeInsight.PluginXmlRegistrationCheckInspectionTest`.
 * The registered classes come from Kotlin sources, so the inspection must resolve them through the Kotlin light classes.
 */
@TestDataPath("\$CONTENT_ROOT/testData/inspections/pluginXmlRegistrationCheck")
@TestApplication
class KtPluginXmlRegistrationCheckInspectionTest {
  private val registrationCheck by pluginXmlRegistrationCheckFixture(
    PathManager.getHomePath() + PluginPathManager.getPluginHomePathRelative("devkit") +
    "/devkit-kotlin-fir-tests/testData/inspections/pluginXmlRegistrationCheck", "kt") { module ->
    ConfigLibraryUtil.configureKotlinRuntime(module)
  }

  @Test
  fun testRegistrationCheck() {
    registrationCheck.doTestRegistrationCheck()
  }
}
