/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.html

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.impl.computeHtmlDocBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.polySymbols.testFramework.checkDocumentationAtCaret
import com.intellij.polySymbols.testFramework.checkLookupItems
import com.intellij.polySymbols.testFramework.checkTextByFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
class HtmlDocumentationTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testMethodName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testMethodName = testInfo.testMethod.get().name
    myFixture.testDataPath = getTestDataPath()
  }

  @Test
  fun testQuickDocumentationHtml5Tag() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <bo<caret>dy onload="">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5TagDialog() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body onload="">
      <dia<caret>log></dialog
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5Attr() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body on<caret>load="">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationAriaAttr() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <div aria-la<caret>bel="Close"></div>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationAriaDeprecatedAttr() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <div aria-gra<caret>bbed="true"></div>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationRoleAttr() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <div ro<caret>le="button"></div>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationInputAutocorrect() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <input type="text" autocor<caret>rect="on">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationInputTypeValue() {
    doTargetTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <input type="check<caret>box">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationRoleValue() {
    doTargetTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <div role="but<caret>ton"></div>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5Svg() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <sv<caret>g>
      </svg>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5SvgImage() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <svg>
      <ima<caret>ge>
      </image>
      </svg>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5Math() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <ma<caret>th>
      </math>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5MathMrow() {
    doTest(
      // language=html
      """
      <!DOCTYPE html>
      <html>
      <body>
      <math>
      <mr<caret>ow>
      </mrow>
      </math>
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml4Tag() {
    doTest(
      // language=html
      """
      <!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN"
         "http://www.w3.org/TR/html4/loose.dtd">
      <html>
      <bo<caret>dy onload="">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml4Attr() {
    doTest(
      // language=html
      """
      <!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN"
         "http://www.w3.org/TR/html4/loose.dtd">
      <html>
      <body on<caret>load="">
      </body>
      </html>
      """.trimIndent()
    )
  }

  @Test
  fun testQuickDocumentationHtml5Script() {
    doTest(
      // language=html
      "<scr<caret>ipt></script>"
    )
  }


  @Test
  fun testQuickDocumentationHtml5MediaEvents() {
    doTest(
      // language=html
      "<video on<caret>stalled=''>"
    )
  }

  @Test
  fun testAttributeQuickDocAtTheEndOfFile(): Unit = timeoutRunBlocking(1.minutes) {
    myFixture.configureByText("attributeQuickDocAtTheEndOfFile.html", "<button popovert<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.checkLookupItems(
        checkDocumentation = true,
        fileName = "attributeQuickDocAtTheEndOfFile",
      ) { true }
    }
  }

  @Test
  fun testInputAttributeQuickDoc(): Unit = timeoutRunBlocking(1.minutes) {
    myFixture.configureByText("attributeQuickDocAtTheEndOfFile.html", "<input type='button' popover<caret>targetaction>")
    withContext(Dispatchers.EDT) {
      myFixture.checkDocumentationAtCaret()
    }
  }

  @Test
  fun testLookupDocWordCompletions() {
    myFixture.configureByText("test.html", "<html lang='en'>la<caret>n")
    runReadActionBlocking {
      val originalElement = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset())
      val documentationProvider = DocumentationManager.getProviderFromElement(originalElement)
      val element = documentationProvider.getDocumentationElementForLookupItem(originalElement!!.getManager(), "lang", originalElement)
      assertNull(element)
    }
  }

  private fun doTest(text: String) {
    myFixture.configureByText("test.html", text)
    var generatedDoc = runReadActionBlocking {
      val originalElement = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset())
      val element = DocumentationManager.getInstance(myFixture.project).findTargetElement(myFixture.getEditor(), myFixture.getFile())
      val documentationProvider = DocumentationManager.getProviderFromElement(originalElement)

      var generatedDoc = documentationProvider.generateDoc(element, originalElement)
      if (generatedDoc == null) {
        generatedDoc = "<no documentation>"
      }
      generatedDoc = StringUtil.convertLineSeparators(generatedDoc.trim())
      generatedDoc + "\n---\n" + documentationProvider.getUrlFor(element, originalElement)
    }
    myFixture.checkTextByFile(generatedDoc, PlatformTestUtil.getTestName(testMethodName, false) + ".expected.html")
  }

  /** Renders the documentation as the hover does, through the documentation targets. */
  private fun doTargetTest(text: String) {
    myFixture.configureByText("test.html", text)
    val generatedDoc = computeHtmlDocBlocking(myFixture.editor, myFixture.file)
                         ?.let { StringUtil.convertLineSeparators(it.trim()) }
                       ?: "<no documentation>"
    myFixture.checkTextByFile(generatedDoc, PlatformTestUtil.getTestName(testMethodName, false) + ".expected.html")
  }

  private fun getTestDataPath(): String {
    return PlatformTestUtil.getCommunityPath() + "/xml/tests/testData/documentation/"
  }
}
