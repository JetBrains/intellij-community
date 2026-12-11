package com.intellij.sh.highlighting

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.IdentifierHighlighterPassFactory
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.intellij.sh.ShTestData
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ShHighlightUsagesInMarkdownTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.testDataPath = ShTestData.getTestDataPath() + "/highlight_usages/"
  }

  @Test
  fun testHighlightUsagesInMarkdownCodeFence(): Unit = timeoutRunBlocking {
    runInEdtAndWait(writeIntent = false) {
      IdentifierHighlighterPassFactory.doWithIdentifierHighlightingEnabled(myFixture.project) {
        runInEdtAndWait {
          myFixture.setReadEditorMarkupModel(true)
          myFixture.configureByFile("highlightUsagesInMarkdown.md")
        }
        myFixture.doHighlighting()
        val actualHighlighterStrings = runReadActionBlocking {
          val hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(myFixture.editor)
          stringify(getIdentifierHighlighters(hostEditor), hostEditor)
        }
        assertThat(actualHighlighterStrings).containsExactlyInAnyOrder("4:1/5 reset", "5:1/5 reset")
      }
    }
  }

  @Test
  fun testManualHighlightUsagesInFileInMarkdownCodeFence(): Unit = timeoutRunBlocking {
    myFixture.configureByFile("highlightUsagesInMarkdown.md")
    myFixture.performEditorAction(IdeActions.ACTION_HIGHLIGHT_USAGES_IN_FILE)

    val actualStrings = readAction {
      val hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(myFixture.editor)
      val document = hostEditor.document
      hostEditor.markupModel.getAllHighlighters()
        .filter { it.textAttributesKey == EditorColors.SEARCH_RESULT_ATTRIBUTES }
        .sortedBy { it.startOffset }
        .map {
          val lineNumber = document.getLineNumber(it.startOffset)
          val columnNumber = it.startOffset - document.getLineStartOffset(lineNumber)
          "${lineNumber + 1}:${columnNumber + 1}/${it.endOffset - it.startOffset} ${document.getText(it.textRange)}"
        }
    }
    assertThat(actualStrings).containsExactlyInAnyOrder("4:1/5 reset", "5:1/5 reset")
  }

  private fun getIdentifierHighlighters(editor: Editor): List<HighlightInfo> {
    return editor.markupModel.getAllHighlighters().asSequence()
      .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
      .filter { it.severity === HighlightInfoType.ELEMENT_UNDER_CARET_SEVERITY }
      .toList()
  }

  private fun stringify(highlighters: List<Segment>, editor: Editor): List<String> {
    val document = editor.document
    return highlighters.sortedBy { it.startOffset }
      .map {
        val range = TextRange(it.startOffset, it.endOffset)
        val lineNumber = document.getLineNumber(range.startOffset)
        val columnNumber = range.startOffset - document.getLineStartOffset(lineNumber)
        "${lineNumber + 1}:${columnNumber + 1}/${range.length} ${document.getText(range)}"
      }
  }
}
