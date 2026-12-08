// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight.actions

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.editorconfig.common.EditorConfigBundle
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.annotations.PropertyKey
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigIntentionTest {
  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/actions/intention/"
  }

  @Test
  fun testInvertBooleanValue(): Unit = doTest()
  @Test
  fun testInvertSpaceValue(): Unit = doTest()
  @Test
  fun testInvertUsualValue() {
    myFixture.configureByFile("$testName/.editorconfig")
    assertIntentionUnavailable()
  }

  private fun doTest() {
    myFixture.configureByFile("$testName/.editorconfig")
    val quickFix = findInvertOptionValueIntention()
    myFixture.launchAction(quickFix)
    myFixture.checkResultByFile("$testName/result.txt")
  }

  private fun findInvertOptionValueIntention(): IntentionAction {
    val availableIntentions = myFixture.availableIntentions
    val intentionName = invertOptionValueIntentionName()
    val result = availableIntentions.firstOrNull { it.text == intentionName }
    return result ?: throw AssertionError("Intention '$intentionName' not found among ${availableIntentions.map(IntentionAction::getText)}")
  }

  private fun assertIntentionUnavailable() {
    val availableIntentions = myFixture.availableIntentions
    val intentionName = invertOptionValueIntentionName()
    assertTrue(
      availableIntentions.none { it.text == intentionName },
      "Intention '$intentionName' should not be available among ${availableIntentions.map(IntentionAction::getText)}",
    )
  }

  private fun invertOptionValueIntentionName() = EditorConfigBundle[INVERT_OPTION_VALUE_KEY]

  private companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()

    @PropertyKey(resourceBundle = EditorConfigBundle.BUNDLE)
    private const val INVERT_OPTION_VALUE_KEY = "intention.invert-option-value"
  }
}
