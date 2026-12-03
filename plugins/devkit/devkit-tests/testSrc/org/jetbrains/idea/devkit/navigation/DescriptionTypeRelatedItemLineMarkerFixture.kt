// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.navigation

import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.devkit.core.icons.DevkitCoreIcons
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.ui.components.JBList
import com.intellij.util.PathUtil

/**
 * The fixture of the tests of the description gutter of inspections and intentions.
 * Create it with [descriptionTypeRelatedItemLineMarkerFixture].
 *
 * The module has the real `platform-analysis` and `platform-ide` libraries.
 */
class DescriptionTypeRelatedItemLineMarkerFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
) {
  /**
   * Copies the `inspectionDescriptions` directory and checks that [inspectionFile] has the description gutter to [descriptionFile].
   */
  fun doTestInspectionDescription(inspectionFile: String, descriptionFile: String) {
    fixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions")
    val gutter = fixture.findGutter(inspectionFile)
    runReadActionBlocking {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter, "Description", DevkitCoreIcons.Gutter.DescriptionFile, descriptionFile)
    }
  }
}

/**
 * Creates a [DescriptionTypeRelatedItemLineMarkerFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path.
 */
fun descriptionTypeRelatedItemLineMarkerFixture(testDataPath: String): TestFixture<DescriptionTypeRelatedItemLineMarkerFixture> =
  testFixture("descriptionTypeRelatedItemLineMarkerFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(LocalInspectionEP::class.java))
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList::class.java))
    }.init()
    initialized(DescriptionTypeRelatedItemLineMarkerFixture(fixture)) {}
  }
