// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.editorActions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.actions.TransposeAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

// tests for rotation only, other tests can be found in com.intellij.openapi.editor.actions.TransposeTest
@TestApplication
class TransposeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    myFixture.testDataPath = PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/java/java-tests/testData"
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
  }

  @Test
  fun `test inline forward rotation`() {
    doTest("json")
  }

  @Test
  fun `test multiline forward rotation`() {
    doTest("json")
  }

  private fun doTest(extension: String) = timeoutRunBlocking {
    val dir = "/codeInsight/rotateSelections"
    val beforeFile = dir + "/" + testName.removePrefix(" ").replace(' ', '_') + "." + extension
    myFixture.configureByFile(beforeFile)
    withContext(Dispatchers.EDT) {
      CommandProcessor.getInstance().executeCommand(myFixture.project, { TransposeAction().handler.execute(myFixture.editor, null, null) }, null, null)
    }
    val afterFile = dir + "/" + testName.removePrefix(" ").replace(' ', '_') + "_after" + "." + extension
    myFixture.checkResultByFile(afterFile)
  }
}
