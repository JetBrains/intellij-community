// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language

import com.intellij.application.options.CodeStyle
import com.intellij.editorconfig.common.syntax.EditorConfigLanguage
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigFormattingTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/formatting"
  }

  private fun doTestWithSettings(settings: CommonCodeStyleSettings.() -> Unit) {
    val file = myFixture.configureByFile("${testName}/before/.editorconfig")

    val languageSettings = CodeStyle.getLanguageSettings(file, EditorConfigLanguage)
    languageSettings.settings()

    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      CodeStyleManager.getInstance(myFixture.project).reformat(file)
    }

    myFixture.checkResultByFile("${testName}/after/.editorconfig")
  }

  @Test
  fun testAlignOnValues(): Unit = doTestWithSettings { ALIGN_GROUP_FIELD_DECLARATIONS = true }

  @Test
  fun testNoAlignment(): Unit = doTestWithSettings { }

  @Test
  fun testSpaceAroundComma(): Unit = doTestWithSettings {
    SPACE_AFTER_COMMA = true
    SPACE_BEFORE_COMMA = true
  }

  @Test
  fun testKeepSpacesAroundComma(): Unit = doTestWithSettings {
    SPACE_AFTER_COMMA = false
    SPACE_BEFORE_COMMA = false
  }
}
