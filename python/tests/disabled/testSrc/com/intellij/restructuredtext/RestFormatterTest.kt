// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.PlatformTestUtil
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
class RestFormatterTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun `test directive`() {
    doTest()
  }

  @Test
  fun `test title`() {
    doTest()
  }

  @Test
  fun `test field list`() {
    doTest()
  }

  private fun doTest(): Unit = timeoutRunBlocking {
    val testName = testName.trim()
    withContext(Dispatchers.EDT) {
      myFixture.configureByFile("formatter/$testName.rst")
      WriteCommandAction.runWriteCommandAction(null) {
        val codeStyleManager = CodeStyleManager.getInstance(myFixture.project)
        val file = myFixture.file
        codeStyleManager.reformat(file)
      }
      myFixture.checkResultByFile("formatter/${testName}_after.rst")
    }
  }
}
