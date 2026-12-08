// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight

import com.intellij.editorconfig.common.plugin.EditorConfigFileType
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigFoldingBuilderTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/folding/"
    // testFolding creates a file with a unique name, for example `___1.editorconfig`, so the `.editorconfig` file name does not apply
    CodeInsightTestFixtureImpl.associateExtensionTemporarily(EditorConfigFileType, "editorconfig", myFixture.testRootDisposable)
  }

  @Test
  fun testSection(): Unit = doTest()
  @Test
  fun testSimpleComment(): Unit = doTest()
  @Test
  fun testBlankLineBetweenComments(): Unit = doTest()
  @Test
  fun testCommentInsideSection(): Unit = doTest()
  @Test
  fun testCommentBetweenHeaderAndOption(): Unit = doTest()
  @Test
  fun testMultipleSections(): Unit = doTest()
  @Test
  fun testTrailingComment(): Unit = doTest()
  @Test
  fun testLongComment(): Unit = doTest()

  private fun doTest() =
    myFixture.testFolding("${myFixture.testDataPath}${testName}/.editorconfig")
}
