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
class EditorConfigStatementUpDownMoverTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = PathManagerEx.getCommunityHomePath() + "/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/actions/moveUpDown/"
  }


  @Test
  fun testMoveFirstOption(): Unit = doTest()
  @Test
  fun testMoveCentralOption(): Unit = doTest()
  @Test
  fun testMoveLastOption(): Unit = doTest()

  @Test
  fun testMoveOptionBetweenSections(): Unit = doTest()

  @Test
  fun testMoveFirstSection(): Unit = doTest()
  @Test
  fun testMoveCentralSection(): Unit = doTest()
  @Test
  fun testMoveLastSection(): Unit = doTest()

  private fun doTest() {
    with(myFixture) {
      configureByFile("$testName/before/.editorconfig")
      performEditorAction(IdeActions.ACTION_MOVE_STATEMENT_UP_ACTION)
      checkResultByFile("$testName/afterUp/.editorconfig")
    }
    timeoutRunBlocking(context = Dispatchers.EDT) {
      FileDocumentManager.getInstance().reloadFromDisk(myFixture.getDocument(myFixture.file))
    }
    with(myFixture) {
      configureByFile("$testName/before/.editorconfig")
      performEditorAction(IdeActions.ACTION_MOVE_STATEMENT_DOWN_ACTION)
      checkResultByFile("$testName/afterDown/.editorconfig")
    }
  }
}
