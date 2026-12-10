package org.jetbrains.plugins.textmate.editor

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.textmate.TextMateService
import org.jetbrains.plugins.textmate.TextMateServiceImpl
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The tests use the built-in bundles. Their indentation patterns have the JavaScript syntax of VS Code.
 */
@TestApplication
class TextMateLineIndentProviderTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking {
    (TextMateService.getInstance() as TextMateServiceImpl).reloadEnabledBundles()
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  @Test
  fun testIncreasePatternWithBareBrace() {
    doTest("main.go", "func main() {<caret>", "func main() {\n    <caret>")
  }

  @Test
  fun testNoIncreaseWithoutPatternMatch() {
    doTest("main.go", "func main() {\n    x := 1<caret>", "func main() {\n    x := 1\n    <caret>")
  }

  @Test
  fun testDecreasePatternOnPreviousLine() {
    doTest("main.go", "func main() {\n    }<caret>", "func main() {\n    }\n<caret>")
  }

  @Test
  fun testOnEnterRuleSuppressesIncrease() {
    // the increase pattern matches the brace, and the `//.*` on-enter rule with the action `none` wins
    doTest("main.go", "func main() {\n    // bar {<caret>", "func main() {\n    // bar {\n    <caret>")
  }

  @Test
  fun testIncreasePatternMatchesPartOfLine() {
    doTest("list.tex", "text \\begin{itemize}<caret>", "text \\begin{itemize}\n    <caret>")
  }

  private fun doTest(fileName: String, source: String, expected: String): Unit = timeoutRunBlocking {
    myFixture.configureByText(fileName, source)
    withContext(Dispatchers.EDT) {
      myFixture.type('\n')
    }
    myFixture.checkResult(expected)
  }
}
