// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.language.codeinsight

import com.intellij.codeInsight.daemon.impl.HighlightInfoType.ELEMENT_UNDER_CARET_READ
import com.intellij.codeInsight.daemon.impl.HighlightInfoType.ELEMENT_UNDER_CARET_WRITE
import com.intellij.codeInsight.daemon.impl.IdentifierHighlighterPassFactory
import com.intellij.codeInsight.daemon.impl.SeveritiesProvider
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigHighlightUsagesTest {
  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/highlightUsages/"
  }

  @Test
  fun testParentlessOption(): Unit = doTest()
  @Test
  fun testSubcaseParentOption(): Unit = doTest()
  @Test
  fun testQualifiedKeyPart(): Unit = doTest()
  @Test
  fun testDeclaration(): Unit = doTest()
  @Test
  fun testReference(): Unit = doTest()
  @Test
  fun testDeclarationWithoutReferences(): Unit = doTest()

  private fun doTest() {
    SeveritiesProvider.EP_NAME.point.registerExtension(SEVERITIES_PROVIDER, myFixture.testRootDisposable)
    val name = testName
    timeoutRunBlocking {
      runInEdtAndWait(writeIntent = false) {
        IdentifierHighlighterPassFactory.doWithIdentifierHighlightingEnabled(myFixture.project) {
          runInEdtAndWait {
            myFixture.configureByFile("${name}/.editorconfig")
            myFixture.setReadEditorMarkupModel(true)
          }
          myFixture.checkHighlighting()
        }
      }
    }
  }

  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()

    private val SEVERITIES_PROVIDER = object : SeveritiesProvider() {
      override fun getSeveritiesHighlightInfoTypes() = listOf(ELEMENT_UNDER_CARET_READ, ELEMENT_UNDER_CARET_WRITE)
    }
  }
}
