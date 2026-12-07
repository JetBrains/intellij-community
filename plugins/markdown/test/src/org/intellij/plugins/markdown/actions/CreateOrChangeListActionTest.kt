package org.intellij.plugins.markdown.actions

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAt
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings
import org.intellij.plugins.markdown.lang.formatter.settings.OrderedListMarker
import org.intellij.plugins.markdown.lang.formatter.settings.UnorderedListMarker
import org.intellij.plugins.markdown.ui.actions.styling.CreateOrChangeListActionGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class CreateOrChangeListActionTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun `test creates unordered lists for multiple carets`() {
    val content = "First line\n\nSecond line"
    val firstLineEnd = content.indexOf('\n')
    val secondLineStart = content.lastIndexOf('\n') + 1
    doMultiCaretTest(
      content,
      "* First line\n\n* Second line",
      CreateOrChangeListActionGroup.UnorderedList(),
      firstSelection = 0 until firstLineEnd,
      secondSelection = secondLineStart until content.length,
    )
  }

  @Test
  fun `test removes unordered lists for multiple carets`() {
    val content = "* First line\n\n* Second line"
    val firstLineEnd = content.indexOf('\n')
    val secondLineStart = content.lastIndexOf('\n') + 3
    doMultiCaretTest(
      content,
      "First line\n\nSecond line",
      CreateOrChangeListActionGroup.UnorderedList(),
      firstSelection = 2 until firstLineEnd,
      secondSelection = secondLineStart until content.length,
    )
  }

  @Test
  fun `test removes unordered list marker only from item at caret`() {
    val content = "* First\n* Second\n* Third"
    val caretOffset = content.indexOf("Third") + "Third".length
    doSelectionTest(
      content,
      "* First\n* Second\nThird",
      CreateOrChangeListActionGroup.UnorderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedListedLines = listOf("Third"),
      expectCaretInList = true,
    )
  }

  @Test
  fun `test removes ordered list marker only from item at caret`() {
    val content = "1. First\n2. Second\n3. Third"
    val caretOffset = content.indexOf("Third") + "Third".length
    doSelectionTest(
      content,
      "1. First\n2. Second\nThird",
      CreateOrChangeListActionGroup.OrderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedListedLines = listOf("Third"),
      expectCaretInList = true,
    )
  }

  @Test
  fun `test renumbers remaining ordered items from one when removing first marker`() {
    val content = "1. First\n2. Second\n3. Third"
    val caretOffset = content.indexOf("First") + "First".length
    doSelectionTest(
      content,
      "First\n1. Second\n2. Third",
      CreateOrChangeListActionGroup.OrderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedListedLines = listOf("Second", "Third"),
      expectCaretOutsideList = true,
    )
  }

  @Test
  fun `test keeps padding of renumbered markers`() {
    val content = "9. Ninth\n10. Tenth\n    more"
    val caretOffset = content.indexOf("Ninth")
    doSelectionTest(
      content,
      "Ninth\n1.  Tenth\n    more",
      CreateOrChangeListActionGroup.OrderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedListedLines = listOf("Tenth", "more"),
    )
  }

  @Test
  fun `test renumbers remaining nested ordered items when removing first nested marker`() {
    val content = "* Alpha\n  1. Beta\n  2. Gamma"
    val caretOffset = content.indexOf("Beta")
    doSelectionTest(
      content,
      "* Alpha\n  Beta\n  1. Gamma",
      CreateOrChangeListActionGroup.OrderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedListedLines = listOf("Gamma"),
    )
  }

  @Test
  fun `test moves nested list one level up when removing parent marker`() {
    val content = "1. Parent\n   * Child\n2. Sibling"
    val caretOffset = content.indexOf("Parent") + "Parent".length
    doSelectionTest(
      content,
      "Parent\n* Child\n2. Sibling",
      CreateOrChangeListActionGroup.OrderedList(),
      selectionStart = caretOffset,
      selectionEnd = caretOffset,
      expectedUnlistedLines = listOf("Parent"),
      expectedListedLines = listOf("Child", "Sibling"),
    )
  }

  @Test
  fun `test removes markers of selected nested items`() {
    doSelectionTest(
      "* Alpha\n  * Beta\n* Gamma",
      "Alpha\nBeta\nGamma",
      CreateOrChangeListActionGroup.UnorderedList(),
      expectedUnlistedLines = listOf("Alpha", "Beta", "Gamma"),
    )
  }

  @Test
  fun `test removes content indent after wide marker`() {
    doSelectionTest("1.  Item\n    more", "Item\nmore", CreateOrChangeListActionGroup.OrderedList())
  }

  @Test
  fun `test removes indent of nested block quote`() {
    doSelectionTest("* Item\n  > quote", "Item\n> quote", CreateOrChangeListActionGroup.UnorderedList())
  }

  @Test
  fun `test keeps block quote prefix of list in block quote`() {
    doSelectionTest("> * Item\n>   more", "> Item\n> more", CreateOrChangeListActionGroup.UnorderedList())
  }

  @Test
  fun `test removes markers only from selected list items`() {
    val content = "* First\n* Second\n* Third\n* Fourth"
    val selectionStart = content.indexOf("* Second")
    val selectionEnd = content.indexOf("* Fourth")
    doSelectionTest(
      content,
      "* First\nSecond\nThird\n* Fourth",
      CreateOrChangeListActionGroup.UnorderedList(),
      selectionStart = selectionStart,
      selectionEnd = selectionEnd,
      expectedListedLines = listOf("Second", "Third"),
    )
  }

  @Test
  fun `test creates unordered list with asterisk by default`() {
    doSelectionTest("First\nSecond", "* First\n* Second", CreateOrChangeListActionGroup.UnorderedList())
  }

  @Test
  fun `test creates unordered list with forced dash`() {
    doSelectionTest(
      "First\nSecond",
      "- First\n- Second",
      CreateOrChangeListActionGroup.UnorderedList(),
      unordered = UnorderedListMarker.DASH,
    )
  }

  @Test
  fun `test creates ordered list with dot by default`() {
    doSelectionTest("First\nSecond", "1. First\n2. Second", CreateOrChangeListActionGroup.OrderedList())
  }

  @Test
  fun `test creates ordered list with forced parenthesis`() {
    doSelectionTest(
      "First\nSecond",
      "1) First\n2) Second",
      CreateOrChangeListActionGroup.OrderedList(),
      ordered = OrderedListMarker.PARENTHESIS,
    )
  }

  @Test
  fun `test creates checkmark list with forced parenthesis`() {
    doSelectionTest(
      "First\nSecond",
      "1) [ ] First\n2) [ ] Second",
      CreateOrChangeListActionGroup.CheckmarkList(),
      ordered = OrderedListMarker.PARENTHESIS,
    )
  }

  @Test
  fun `test converts ordered list to unordered list with forced plus`() {
    doSelectionTest(
      "1. First\n2. Second",
      "+ First\n+ Second",
      CreateOrChangeListActionGroup.UnorderedList(),
      unordered = UnorderedListMarker.PLUS,
    )
  }

  @Test
  fun `test converts dot list to forced parenthesis`() {
    doSelectionTest(
      "1. First\n2. Second",
      "1) First\n2) Second",
      CreateOrChangeListActionGroup.OrderedList(),
      ordered = OrderedListMarker.PARENTHESIS,
    )
  }

  @Test
  fun `test removes ordered list with forced parenthesis`() {
    doSelectionTest(
      "1) First\n2) Second",
      "First\nSecond",
      CreateOrChangeListActionGroup.OrderedList(),
      ordered = OrderedListMarker.PARENTHESIS,
    )
  }

  @Test
  fun `test converts checkmark list to forced parenthesis and keeps the checkboxes`() {
    doSelectionTest(
      "1. [ ] First\n2. [x] Second",
      "1) [ ] First\n2) [x] Second",
      CreateOrChangeListActionGroup.CheckmarkList(),
      ordered = OrderedListMarker.PARENTHESIS,
    )
  }

  @Test
  fun `test converts asterisk list to forced dash`() {
    doSelectionTest(
      "* First\n* Second",
      "- First\n- Second",
      CreateOrChangeListActionGroup.UnorderedList(),
      unordered = UnorderedListMarker.DASH,
    )
  }

  @Test
  fun `test removes unordered list with forced dash`() {
    doSelectionTest(
      "- First\n- Second",
      "First\nSecond",
      CreateOrChangeListActionGroup.UnorderedList(),
      unordered = UnorderedListMarker.DASH,
    )
  }

  @Test
  fun `test removes unordered list with dash marker`() {
    doSelectionTest("- First\n- Second", "First\nSecond", CreateOrChangeListActionGroup.UnorderedList())
  }

  @Test
  fun `test removes unordered list with plus marker`() {
    doSelectionTest("+ First\n+ Second", "First\nSecond", CreateOrChangeListActionGroup.UnorderedList())
  }

  private fun doSelectionTest(
    content: String,
    expected: String,
    action: AnAction,
    unordered: UnorderedListMarker = UnorderedListMarker.KEEP,
    ordered: OrderedListMarker = OrderedListMarker.KEEP,
    selectionStart: Int = 0,
    selectionEnd: Int = content.length,
    expectedUnlistedLines: List<String> = emptyList(),
    expectedListedLines: List<String> = emptyList(),
    expectCaretOutsideList: Boolean = false,
    expectCaretInList: Boolean = false,
  ): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      CodeStyle.doWithTemporarySettings(myFixture.project, CodeStyle.getSettings(myFixture.project)) { settings ->
        settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java).apply {
          unorderedListMarker = unordered
          orderedListMarker = ordered
        }
        val editor = myFixture.editor
        if (selectionStart == selectionEnd) {
          editor.caretModel.moveToOffset(selectionStart)
        }
        else {
          editor.caretModel.primaryCaret.setSelection(selectionStart, selectionEnd)
        }
        executeCommand(myFixture.project, editor.document) {
          EditorTestUtil.executeAction(editor, true, action)
        }
        assertEquals(expected, editor.document.text)
        if (expectedUnlistedLines.isNotEmpty() || expectedListedLines.isNotEmpty() || expectCaretOutsideList || expectCaretInList) {
          PsiDocumentManager.getInstance(myFixture.project).commitDocument(editor.document)
          for (line in expectedUnlistedLines) {
            val offset = editor.document.text.indexOf(line)
            assertNull(myFixture.file.getListItemAt(offset, editor.document), "$line should not be a list item")
          }
          for (line in expectedListedLines) {
            val offset = editor.document.text.indexOf(line)
            assertNotNull(myFixture.file.getListItemAt(offset, editor.document), "$line should remain a list item")
          }
          if (expectCaretOutsideList) {
            assertNull(myFixture.file.getListItemAt(editor.caretModel.offset, editor.document), "caret should be outside a list")
          }
          if (expectCaretInList) {
            assertNotNull(myFixture.file.getListItemAt(editor.caretModel.offset, editor.document), "caret should remain in a list")
          }
        }
      }
    }
  }

  private fun doMultiCaretTest(
    content: String,
    expected: String,
    action: AnAction,
    firstSelection: IntRange,
    secondSelection: IntRange,
  ): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor
      editor.caretModel.primaryCaret.setSelection(firstSelection.first, firstSelection.last + 1)
      val secondCaret = editor.caretModel.addCaret(editor.offsetToVisualPosition(secondSelection.first))!!
      secondCaret.setSelection(secondSelection.first, secondSelection.last + 1)
      executeCommand(myFixture.project, editor.document) {
        EditorTestUtil.executeAction(editor, true, action)
      }
      assertEquals(expected, editor.document.text)
    }
  }

  private inline fun executeCommand(project: Project, document: Document, crossinline block: () -> Unit) {
    CommandProcessor.getInstance().executeCommand(project, Runnable { block() }, "", null, document)
  }
}
