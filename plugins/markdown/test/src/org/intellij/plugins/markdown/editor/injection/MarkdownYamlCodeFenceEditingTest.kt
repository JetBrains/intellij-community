// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.injection

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.jetbrains.yaml.YAMLLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Checks that editing in a YAML code fence gives the same result as editing in a YAML file (IJPL-91013).
 * The `markdownUsesTabs` parameter makes Markdown indent with a tab character of size 4, like the `.editorconfig` of the report.
 * The test sets these values in the code style settings, not in an `.editorconfig` file.
 */
@TestApplication
class MarkdownYamlCodeFenceEditingTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @ParameterizedTest(name = "markdownUsesTabs={0}")
  @ValueSource(booleans = [false, true])
  fun `enter keeps yaml indent`(markdownUsesTabs: Boolean) {
    doTest(markdownUsesTabs, "version:<caret>") {
      myFixture.type("\nmajor: 1\nminor:\n- \"hello\"\n- \"world\"")
    }
  }

  @ParameterizedTest(name = "markdownUsesTabs={0}")
  @ValueSource(booleans = [false, true])
  fun `tab without selection inserts yaml indent`(markdownUsesTabs: Boolean) {
    val content = """
      model:
        defaults:
          <caret>
    """.trimIndent()
    doTest(markdownUsesTabs, content) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_TAB)
    }
  }

  @ParameterizedTest(name = "markdownUsesTabs={0}")
  @ValueSource(booleans = [false, true])
  fun `tab indents selection by yaml indent`(markdownUsesTabs: Boolean) {
    val content = """
      model:
      <selection>defaults:
        name: unnamed item<caret></selection>
    """.trimIndent()
    doTest(markdownUsesTabs, content) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
    }
  }

  @ParameterizedTest(name = "markdownUsesTabs={0}")
  @ValueSource(booleans = [false, true])
  fun `shift tab unindents selection by one yaml level`(markdownUsesTabs: Boolean) {
    val content = """
      model:
      <selection>  defaults:
          name: unnamed item<caret></selection>
    """.trimIndent()
    doTest(markdownUsesTabs, content) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
    }
  }

  private fun doTest(markdownUsesTabs: Boolean, content: String, action: () -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val project = myFixture.project
      CodeStyle.doWithTemporarySettings(project, CodeStyle.getSettings(project)) { settings ->
        settings.getCommonSettings(YAMLLanguage.INSTANCE).indentOptions!!.apply {
          USE_TAB_CHARACTER = false
          TAB_SIZE = 2
          INDENT_SIZE = 2
        }
        if (markdownUsesTabs) {
          settings.getCommonSettings(MarkdownLanguage.INSTANCE).indentOptions!!.apply {
            USE_TAB_CHARACTER = true
            TAB_SIZE = 4
            INDENT_SIZE = 4
          }
        }

        myFixture.configureByText("baseline.yaml", content)
        action()
        val expected = textWithMarkers(myFixture.editor)

        val fencePrefix = "```yaml\n"
        val fenceSuffix = "\n```"
        myFixture.configureByText("fence.md", fencePrefix + content + fenceSuffix)
        runReadActionBlocking { InjectionTestFixture(myFixture).assertInjectedLangAtCaret("yaml") }
        action()
        val actual = textWithMarkers(myFixture.editor)

        assertEquals(fencePrefix + expected + fenceSuffix, actual)
      }
    }
  }

  private fun textWithMarkers(injectedOrHostEditor: Editor): String {
    val editor = InjectedLanguageEditorUtil.getTopLevelEditor(injectedOrHostEditor)
    val text = StringBuilder(editor.document.text)
    val markers = mutableListOf(editor.caretModel.offset to "<caret>")
    val selectionModel = editor.selectionModel
    if (selectionModel.hasSelection()) {
      markers += selectionModel.selectionStart to "<selection>"
      markers += selectionModel.selectionEnd to "</selection>"
    }
    for ((offset, marker) in markers.sortedWith(compareByDescending<Pair<Int, String>> { it.first }.thenBy { it.second })) {
      text.insert(offset, marker)
    }
    return text.toString()
  }
}
