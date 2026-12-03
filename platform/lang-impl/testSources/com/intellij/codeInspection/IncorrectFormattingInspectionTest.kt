// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInspection

import com.intellij.codeInspection.incorrectFormatting.IncorrectFormattingInspection
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo


@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/platform/lang-impl/testData/codeInspection/incorrectFormatting")
class IncorrectFormattingInspectionTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun testBodyNormal(): Unit = doTest()
  @Test
  fun testBodyGlobalWarning(): Unit = doTest()

  @Test
  fun testBodyWrongIndents(): Unit = doTest(reportPerFile = false)
  @Test
  fun testBodyExtraSpace(): Unit = doTest(reportPerFile = false)
  @Test
  fun testBodyExtraLine(): Unit = doTest(reportPerFile = false)

  @Test
  fun testInvalidFile(): Unit = doTest()

  private fun doTest(reportPerFile: Boolean = true, extension: String = "xml") {
    myFixture.enableInspections(IncorrectFormattingInspection(reportPerFile, kotlinOnly = false))
    myFixture.testHighlighting(true, false, true, "$testName.$extension")
  }
}
