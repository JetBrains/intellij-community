// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.injection

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class MarkdownFragmentEditorTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun `test new last line`() {
    doTest(
      """
        ```text
        one
        two<caret>
        ```
      """.trimIndent(),
      """
        ```text
        one
        two
        three
        ```
      """.trimIndent()
    )
  }

  @Test
  fun `test new last line in list item`() {
    doTest(
      """
        - item

          ```text
          one
          two<caret>
          ```
      """.trimIndent(),
      """
        - item

          ```text
          one
          two
          three
          ```
      """.trimIndent()
    )
  }

  @Test
  fun `test new last line in block quote`() {
    doTest(
      """
        > ```text
        > one
        > two<caret>
        > ```
      """.trimIndent(),
      """
        > ```text
        > one
        > two
        > three
        > ```
      """.trimIndent()
    )
  }

  @Test
  fun `test new last line in block quote with opening indent`() {
    doTest(
      """
        >   ```text
        >   one
        >   two<caret>
        >   ```
      """.trimIndent(),
      """
        >   ```text
        >   one
        >   two
        >   three
        >   ```
      """.trimIndent()
    )
  }

  @Test
  fun `test new last line in top-level fence with opening indent`() {
    doTest(
      "  ```text\n  one\n  two<caret>\n  ```",
      "  ```text\n  one\n  two\n  three\n  ```"
    )
  }

  @Test
  fun `test typing in block quote`() {
    doTest(
      """
        > ```text
        > one<caret>
        > two
        > ```
      """.trimIndent(),
      """
        > ```text
        > oneX
        > two
        > ```
      """.trimIndent(),
      typed = "X"
    )
  }

  @Test
  fun `test typing in block quote in list item in block quote`() {
    doTest(
      """
        > - > ```text
        >   > one
        >   > two<caret>
        >   > ```
      """.trimIndent(),
      """
        > - > ```text
        >   > one
        >   > twoX
        >   > ```
      """.trimIndent(),
      typed = "X"
    )
  }

  private fun doTest(before: String, after: String, typed: String = "\nthree") {
    myFixture.configureByText("test.md", before)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val fragmentEditor = InjectionTestFixture(myFixture).openInFragmentEditor()
        fragmentEditor.type(typed)
        PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
        myFixture.checkResult(after)
      }
    }
  }
}
