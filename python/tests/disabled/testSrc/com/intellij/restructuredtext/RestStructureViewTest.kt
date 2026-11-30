// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PlatformTestUtil.assertTreeEqual
import com.intellij.testFramework.StructureViewComponentTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/plugins/restructuredtext/testData")
class RestStructureViewTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun `test plain structure`() {
    doTest("-plain structure.rst\n" +
           " Chapter 1 Title\n" +
           " Chapter 2 Title\n")
  }

  @Test
  fun `test file beginning`() {
    doTest("-file beginning.rst\n" +
           " Chapter 1 Title\n" +
           " Chapter 2 Title\n")
  }

  @Test
  fun `test one inner section`() {
    doTest("-one inner section.rst\n" +
           " -Chapter 1 Title\n" +
           "  -Section 1.1 Title\n" +
           "   Subsection 1.1.1 Title\n" +
           "  Section 1.2 Title\n" +
           " Chapter 2 Title\n")
  }

  @Test
  fun `test tree`() {
    doTest("-tree.rst\n" +
           " -Hello, world\n" +
           "  -A section\n" +
           "   -A subsection\n" +
           "    A sub-subsection\n" +
           "    An other one\n" +
           "  -Back up\n" +
           "   And down\n" +
           "   -twice\n" +
           "    with feelings\n")
  }

  private fun doTest(expected: String): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.configureByFile("/structureView/" + testName.trim() + ".rst")
      StructureViewComponentTestUtil.testStructureView(myFixture) { svc ->
        PlatformTestUtil.expandAll(svc.tree)
        assertTreeEqual(svc.tree, expected)
      }
    }
  }
}
