// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.inspections

import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.PathUtil
import org.jetbrains.idea.devkit.inspections.InspectionDescriptionNotFoundInspection
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestDataPath("\$CONTENT_ROOT/testData/inspections/inspectionDescription")
@TestApplication
class KtInspectionDescriptionNotFoundInspectionTest {

  private val myFixture by javaModuleCodeInsightFixture(
    PathManager.getHomePath() + DevkitKtTestsUtil.TESTDATA_PATH + "inspections/inspectionDescription"
  ) { moduleBuilder ->
    moduleBuilder.addLibrary("core-api", PathUtil.getJarPathForClass(LanguageExtensionPoint::class.java))
    moduleBuilder.addLibrary("analysis-api", PathUtil.getJarPathForClass(LocalInspectionEP::class.java))
  }

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(InspectionDescriptionNotFoundInspection::class.java)
  }

  @Test
  fun testHighlightingForDescription() {
    myFixture.testHighlighting("MyInspection.kt")
  }

  @Test
  fun testOverridePathMethod() {
    myFixture.testHighlighting("MyOverridePathMethodInspection.kt")
  }

  @Test
  fun testHighlightingForDescriptionCustomShortName() {
    myFixture.testHighlighting("MyInspectionCustomShortName.kt")
  }

  @Test
  fun testWithDescription() {
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions")
    myFixture.testHighlighting("MyWithDescriptionInspection.kt")
  }

  @Test
  fun testWithDescriptionCustomShortName() {
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions")
    myFixture.testHighlighting("MyWithDescriptionCustomShortNameInspection.kt")
  }

}
