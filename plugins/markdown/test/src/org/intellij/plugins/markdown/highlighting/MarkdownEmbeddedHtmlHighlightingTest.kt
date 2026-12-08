// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.highlighting

import com.intellij.codeInspection.htmlInspections.XmlInspectionToolProvider
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.html.HTMLLanguage
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownHeader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/plugins/markdown/test/data/highlighting")
class MarkdownEmbeddedHtmlHighlightingTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun testHtmlBlockContentIsHighlightedAsHtml() {
    val text = """
        Some text.

        <section class="hero">
          <div id="main">Hello</div>
        </section>
        
        <!--comment-->
      """.trimIndent()
    val file = myFixture.configureByText("test.md", text)
    myFixture.checkHighlighting()

    timeoutRunBlocking { readAction { EditorTestUtil.testFileSyntaxHighlighting(file, "${myFixture.testDataPath}/${testName}.txt", true) } }
  }

  @Test
  fun testInlineHtmlContentIsHighlightedAsHtml() {
    val file = myFixture.configureByText("test.md", "Some text with embedded <b>html</b>.")
    timeoutRunBlocking { readAction { EditorTestUtil.testFileSyntaxHighlighting(file, "${myFixture.testDataPath}/${testName}.txt", true) } }
  }

  @Test
  fun testAnchorsOfLinksInHtmlBlocks() {
    myFixture.enableInspections(XmlInspectionToolProvider())
    myFixture.addFileToProject("target.md", """
      ## Some section

      <div ID="block-id">text</div>

      Text <a name="Inline-Name"></a> with a tag.
    """.trimIndent())
    myFixture.configureByText("source.md", """
      ## Local section

      ## Café

      ## Map

      > ## Quoted section

      - ## Listed section

      Text <a name="Inline-Name"></a> with a tag and <a data-id="data"></a> with no anchor.

      <table>
        <tr><td><a href="target.md#some-section">heading of another file</a></td></tr>
      </table>

      <div>
        <a href="#local-section">heading</a>
        <a href="#caf%C3%A9">encoded heading</a>
        <a href="#quoted-section">heading in a block quote</a>
        <a href="#listed-section">heading in a list</a>
        <a href="#Inline-Name">tag in a paragraph</a>
        <a href="target.md#block-id">HTML block of another file</a>
        <a href="target.md#Inline-Name">tag in a paragraph of another file</a>
        <a href="target.md#<warning>missing</warning>">missing</a>
        <a href="#<warning>missing</warning>">missing</a>
        <a href="#<warning>data</warning>">not an anchor</a>
        <img alt="not a link" src="target.md" usemap="#<warning>map</warning>">
      </div>
    """.trimIndent())
    myFixture.checkHighlighting(true, false, true)
    // An unresolved anchor is the problem of the anchor inspection, not of the inspection of unresolved files.
    val warnings = myFixture.doHighlighting(HighlightSeverity.WARNING)
    assertEquals(List(4) { "HtmlUnknownAnchorTarget" }, warnings.map { it.inspectionToolId })
  }

  @Test
  fun testAnchorOfLinkResolvesToHtmlAnchorBeforeHeading() {
    myFixture.addFileToProject("target.md", """<div id="block-id">text</div>""")
    assertInstanceOf(XmlAttributeValue::class.java, resolveHref("#shared", """<div id="shared">text</div>"""))
    // The `name` of a tag other than `<a>` and `<map>` is not an anchor.
    assertInstanceOf(MarkdownHeader::class.java, resolveHref("#shared", """<form><input name="shared"></form>"""))
    assertEquals("target.md", resolveHref("target.md#block-id", "")?.containingFile?.name)
  }

  @Test
  fun testAnchorCompletionSuggestsHtmlIds() {
    myFixture.configureByText("test.md", """<div id="first"><a id="second" href="#<caret>">link</a></div>""")
    myFixture.completeBasic()
    assertEquals(listOf("first", "second"), myFixture.lookupElementStrings.orEmpty().sorted())
  }

  private fun resolveHref(href: String, html: String): PsiElement? {
    val link = """<div><a href="${href.replace("#", "#<caret>")}">link</a></div>"""
    val file = myFixture.configureByText("test.md", "## Shared\n\n$html\n\n$link")
    return timeoutRunBlocking {
      readAction { file.viewProvider.findReferenceAt(myFixture.caretOffset, HTMLLanguage.INSTANCE)?.resolve() }
    }
  }

  @Test
  fun testMultilineHtmlComment() {
    val text = """
        Some text.

        <!--
        multiline
        comment
        -->

        Trailing text.
      """.trimIndent()
    val file = myFixture.configureByText("test.md", text)
    timeoutRunBlocking { readAction { EditorTestUtil.testFileSyntaxHighlighting(file, "${myFixture.testDataPath}/${testName}.txt", true) } }
  }
}
