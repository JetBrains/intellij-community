package com.intellij.sh.highlighting

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.IdentifierHighlighterPassFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.sh.ShTestData
import com.intellij.sh.psi.ShFile
import com.intellij.testFramework.ExtensionTestUtil.maskExtensions
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class ShHighlightUsagesTest {
  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = ShTestData.getTestDataPath() + "/highlight_usages/"
  }

  @Test
  fun testCallCommands(): Unit = timeoutRunBlocking {
    doTest("3:5/5 reset", "4:5/5 reset")
    suppressOccurrences(myFixture.testRootDisposable)
    doTest()
  }

  @Test
  fun testCallFunction(): Unit = timeoutRunBlocking {
    doTest("2:10/7 my_func", "6:1/7 my_func")
    suppressOccurrences(myFixture.testRootDisposable)
    doTest("2:10/7 my_func", "6:1/7 my_func")
  }

  private fun doTest(vararg expectedHighlighting: String) {
    runInEdtAndWait(writeIntent = false) {
      IdentifierHighlighterPassFactory.doWithIdentifierHighlightingEnabled(myFixture.project) {
        runInEdtAndWait {
          myFixture.setReadEditorMarkupModel(true)
          myFixture.configureByFile("$testName.sh")
        }
        myFixture.doHighlighting()
        val actualHighlighterStrings = runReadActionBlocking {
          val editor = myFixture.editor
          stringify(getIdentifierHighlighters(editor), editor)
        }
        assertThat(actualHighlighterStrings).containsExactlyInAnyOrderElementsOf(expectedHighlighting.toList())
      }
    }
  }

  private fun getIdentifierHighlighters(editor: Editor): List<HighlightInfo> {
    return editor.getMarkupModel().getAllHighlighters().asSequence()
      .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
      .filter { it.severity === HighlightInfoType.ELEMENT_UNDER_CARET_SEVERITY }
      .toList()
  }

  private fun stringify(highlighters: List<Segment>, editor: Editor): List<String> {
    val document = editor.document
    return highlighters.sortedBy { it.getStartOffset() }
      .map {
        val range = TextRange(it.getStartOffset(), it.getEndOffset())
        val lineNumber = document.getLineNumber(range.startOffset)
        val columnNumber = range.startOffset - document.getLineStartOffset(lineNumber)
        "${lineNumber + 1}:${columnNumber + 1}/${range.length} ${document.getText(range)}"
      }
  }

  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()

    @JvmStatic
    fun suppressOccurrences(testRootDisposable: Disposable) {
      val alwaysSuppressed = object : ShOccurrencesHighlightingSuppressor {
        override fun suppressOccurrencesHighlighting(editor: Editor, file: ShFile): Boolean = true
      }
      maskExtensions(ShOccurrencesHighlightingSuppressor.EP_NAME, listOf(alwaysSuppressed), testRootDisposable)
    }
  }
}
