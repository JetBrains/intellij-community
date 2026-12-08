// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.editorconfig.language.codeinsight.refactoring.EditorConfigRenameHandler
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigRefactoringTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/refactoring/"
  }

  @Test
  fun testRenameDeclarations(): Unit = doInplaceTest("my_rule")
  @Test
  fun testRenameReferenceAndDeclarations(): Unit = doInplaceTest("my_symbols")
  @Test
  fun testRenameDeclarationAndReferences(): Unit = doInplaceTest("my_style")

  @Test
  fun testCrossFileRename() {
    val before = "$testName/before/.editorconfig"
    val beforeSubfolder = "$testName/before/subfolder/.editorconfig"
    val after = "$testName/after/.editorconfig"
    val afterSubfolder = "$testName/after/subfolder/.editorconfig"
    with(myFixture) {
      configureByFiles(before, beforeSubfolder)
      timeoutRunBlocking(context = Dispatchers.EDT) {
        renameElementAtCaret("my_new_style")
        checkResultByFile(before, after, false)
        checkResultByFile(beforeSubfolder, afterSubfolder, false)
      }
    }
  }

  private fun doInplaceTest(newName: String) {
    myFixture.configureByFile("$testName/before/.editorconfig")
    timeoutRunBlocking(context = Dispatchers.EDT) {
      CodeInsightTestUtil.doInlineRename(EditorConfigRenameHandler(), newName, myFixture)
      myFixture.checkResultByFile("$testName/after/.editorconfig")
    }
  }
}
