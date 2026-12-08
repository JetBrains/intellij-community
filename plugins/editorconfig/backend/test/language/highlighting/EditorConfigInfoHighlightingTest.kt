// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.highlighting

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigInfoHighlightingTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/highlighting/info/"
  }

  @Test
  fun testRootDeclaration(): Unit = doTest()
  @Test
  fun testSimpleHeader(): Unit = doTest()
  @Test
  fun testCharClass(): Unit = doTest()
  @Test
  fun testPatternVariants(): Unit = doTest()
  @Test
  fun testComplexSection(): Unit = doTest()
  @Test
  fun testSingleOption(): Unit = doTest()
  @Test
  fun testComplexFile(): Unit = doTest()

  private fun doTest() {
    myFixture.testHighlighting(false, true, false, "${testName}/.editorconfig")
  }
}
