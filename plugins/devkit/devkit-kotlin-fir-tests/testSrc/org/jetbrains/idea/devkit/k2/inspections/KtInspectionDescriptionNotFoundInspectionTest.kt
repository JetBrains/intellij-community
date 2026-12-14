// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.inspections

import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import org.jetbrains.idea.devkit.inspections.InspectionDescriptionNotFoundInspection
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil

@TestDataPath("\$CONTENT_ROOT/testData/inspections/inspectionDescription")
class KtInspectionDescriptionNotFoundInspectionTest : JavaCodeInsightFixtureTestCase() {

  override fun runInDispatchThread(): Boolean = false

  override fun getBasePath(): String {
    return DevkitKtTestsUtil.TESTDATA_PATH + "inspections/inspectionDescription"
  }

  override fun tuneFixture(moduleBuilder: JavaModuleFixtureBuilder<*>) {
    moduleBuilder.addLibrary("core-api", PathUtil.getJarPathForClass(LanguageExtensionPoint::class.java))
    moduleBuilder.addLibrary("analysis-api", PathUtil.getJarPathForClass(LocalInspectionEP::class.java))
  }

  @Throws(Exception::class)
  override fun setUp() = runInEdtAndWait {
    super.setUp()
    myFixture.enableInspections(InspectionDescriptionNotFoundInspection::class.java)
  }

  fun testHighlightingForDescription() {
    myFixture.testHighlighting("MyInspection.kt")
  }

  fun testOverridePathMethod() {
    myFixture.testHighlighting("MyOverridePathMethodInspection.kt")
  }

  fun testHighlightingForDescriptionCustomShortName() {
    myFixture.testHighlighting("MyInspectionCustomShortName.kt")
  }

  fun testWithDescription() {
    runInEdtAndWait { myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions") }
    myFixture.testHighlighting("MyWithDescriptionInspection.kt")
  }

  fun testWithDescriptionCustomShortName() {
    runInEdtAndWait { myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions") }
    myFixture.testHighlighting("MyWithDescriptionCustomShortNameInspection.kt")
  }

}
