// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight.actions

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigMoveElementLeftRightHandlerTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = PathManagerEx.getCommunityHomePath() + "/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/actions/moveLeftRight/"
  }

  @Test
  fun testMoveCentralValue(): Unit = doTest()
  @Test
  fun testMoveFirstValue(): Unit = doTest()
  @Test
  fun testMoveLastValue(): Unit = doTest()
  @Test
  fun testMoveElementInPair(): Unit = doTest()
  @Test
  fun testMoveFirstPattern(): Unit = doTest()

  private fun doTest() {
    with(myFixture) {
      configureByFile("$testName/before/.editorconfig")
      performEditorAction(IdeActions.MOVE_ELEMENT_LEFT)
      checkResultByFile("$testName/afterLeft/.editorconfig")
    }
    timeoutRunBlocking(context = Dispatchers.EDT) {
      FileDocumentManager.getInstance().reloadFromDisk(myFixture.getDocument(myFixture.file))
    }
    with(myFixture) {
      configureByFile("$testName/before/.editorconfig")
      performEditorAction(IdeActions.MOVE_ELEMENT_RIGHT)
      checkResultByFile("$testName/afterRight/.editorconfig")
    }
  }
}
