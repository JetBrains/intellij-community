// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.folding

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.yaml.folding.YAMLFoldingSettings.Companion.getInstance
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class YAMLFoldingTest {
  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testMethodName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testMethodName = testInfo.testMethod.get().name
    myFixture.testDataPath = getTestDataPath()
  }

  @Test
  fun testFolding() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testSequenceFolding() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testRuby18677() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testRuby22423() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testComments() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testRegionFolding() {
    withDefaultFoldingSettings { defaultTest() }
  }

  @Test
  fun testAbbreviationLimit1() {
    withFoldingSettings(true, 1) { defaultTest() }
  }

  @Test
  fun testAbbreviationLimit2() {
    withFoldingSettings(true, 2) { defaultTest() }
  }

  @Test
  fun testAbbreviationLimit8() {
    withFoldingSettings(true, 8) { defaultTest() }
  }

  @Test
  fun testNoAbbreviation() {
    withFoldingSettings(false, 8) { defaultTest() }
  }

  fun defaultTest() {
    myFixture.testFolding("${getTestDataPath()}${PlatformTestUtil.getTestName(testMethodName, true)}.yaml")
  }

  private fun getTestDataPath(): String {
    return "$TEST_DATA_PATH/folding/data/"
  }

  private fun withFoldingSettings(useAbbreviation: Boolean, abbreviationLengthLimit: Int, action: () -> Unit) {
    val settings = getInstance()
    val originalUseAbbreviation = settings.useAbbreviation
    val originalAbbreviationLengthLimit = settings.abbreviationLengthLimit
    try {
      settings.useAbbreviation = useAbbreviation
      settings.abbreviationLengthLimit = abbreviationLengthLimit
      action()
    }
    finally {
      settings.useAbbreviation = originalUseAbbreviation
      settings.abbreviationLengthLimit = originalAbbreviationLengthLimit
    }
  }

  private fun withDefaultFoldingSettings(action: () -> Unit) {
    withFoldingSettings(true, 20, action)
  }

  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()

    const val RELATIVE_TEST_DATA_PATH: String = "/plugins/yaml/backend/testData/org/jetbrains/yaml/"
    val TEST_DATA_PATH: String = PathManagerEx.getCommunityHomePath() + RELATIVE_TEST_DATA_PATH
  }
}