package org.intellij.plugins.markdown.editor.lists

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.editor.executeAction
import org.intellij.plugins.markdown.editor.markdownCodeInsightSettingsFixture
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings.ListNumberingType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ListItemTabHandlerAdditionalTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val settings by markdownCodeInsightSettingsFixture { it.renumberListsOnType = false }

  // Tests use the list marker width by default. Tests with fixed indentation enable that setting explicitly.
  @BeforeEach
  fun setUp() {
    val settings = CodeStyle.getSettings(myFixture.project)
    settings.getCommonSettings(MarkdownLanguage.INSTANCE).indentOptions!!.INDENT_SIZE = 4
    settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java).USE_FIXED_INDENTS_FOR_SUBLISTS = false
  }

  @Test
  fun `test tab and shift tab renumber the outer item of an inline list`(): Unit = timeoutRunBlocking {
    val original = "4. parent\n   1. child\n5. 1. inline<caret>"
    myFixture.configureByText("some.md", original)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("4. parent\n   1. child\n   2. 1. inline<caret>")
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult(original)
    }
  }

  @Test
  fun `test tab renumbers a following item with an inline list`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", "1. parent\n2. moved<caret>\n3. 1. inline\n4. next")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("1. parent\n   1. moved<caret>\n2. 1. inline\n3. next")
    }
  }

  @Test
  fun `test tab handles a list item becoming code with renumbering enabled`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", "- first<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("    - first<caret>")
    }
  }

  @Test
  fun `test tab and shift tab renumber only the item at the caret by default`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", "4. parent\n5. child<caret>\n9. next")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("4. parent\n   1. child<caret>\n9. next")
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("4. parent\n5. child<caret>\n9. next")
    }
  }

  @Test
  fun `test tab continues the previous number only on selected lines`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", """
      1) parent
         1) child
         5) child
      <selection>2) first
      3) second
      </selection>8) next
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      indentSelection()
      myFixture.checkResult("""
        1) parent
           1) child
           5) child
           6) first
           7) second
        8) next
      """.trimIndent())
    }
  }

  @Test
  fun `test shift tab renumbers only the selected items by default`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", """
      1. parent
         1. first
      <selection>   7. second
         8. third</selection>
         9. fourth
      5. next
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("""
        1. parent
           1. first
        2. second
        3. third
           9. fourth
        5. next
      """.trimIndent())
    }
  }

  @Test
  fun `test shift tab copies the previous number without renumbering the list`(): Unit = timeoutRunBlocking {
    settings.state.listNumberingType = ListNumberingType.PREVIOUS_NUMBER
    myFixture.configureByText("some.md", "4. parent\n   1. nested<caret>\n7. next")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("4. parent\n4. nested<caret>\n7. next")
    }
  }

  @Test
  fun `test tab uses ones in each list that intersects the selection`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    settings.state.listNumberingType = ListNumberingType.ONES
    myFixture.configureByText("some.md", """
      1. first
      2. second
      <selection>3. third

      ---

      1. fourth</selection>
      2. fifth
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      indentSelection()
      myFixture.checkResult("""
        1. first
        1. second
           1. third

        ---

           1. fourth
        1. fifth
      """.trimIndent())
    }
  }

  @Test
  fun `test tab starts an empty nested list at one`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    myFixture.configureByText("some.md", "1. parent\n2. <caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("1. parent\n    1. <caret>")
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("1. parent\n2. <caret>")
    }
  }

  @Test
  fun `test shift tab keeps children under a wider marker`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", """
      9. parent
         1. moved<caret>
            1. child
      10. next
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("""
        9. parent
        10. moved<caret>
            1. child
        11. next
      """.trimIndent())
    }
  }

  @Test
  fun `test tab renumbers all levels in the selection and leaves other sublists alone`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", """
      1. parent
      <selection>3. first
         1. child
         7. child
      4. second</selection>
      9. next
         1. other
         8. other
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      indentSelection()
      myFixture.checkResult("""
        1. parent
           1. first
              1. child
              2. child
           2. second
        2. next
           1. other
           8. other
      """.trimIndent())
    }
  }

  @Test
  fun `test shift tab renumbers both parts of the split list and the outer list`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", """
      1. parent
         1. first
         6. second
         7. moved<caret>
         8. third
         9. fourth
      2. next
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("""
        1. parent
           1. first
           2. second
        2. moved<caret>
           1. third
           2. fourth
        3. next
      """.trimIndent())
    }
  }

  @Test
  fun `test shift tab renumbers the sublist of the moved item`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", "1. parent\n   1. moved<caret>\n      1. kid\n      5. kid")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("1. parent\n2. moved<caret>\n   1. kid\n   2. kid")
    }
  }

  @Test
  fun `test shift tab starts the second part of the split list at one after a blank line`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", "1. parent\n   1. first\n   2. moved<caret>\n\n   3. third")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("1. parent\n   1. first\n2. moved<caret>\n\n   1. third")
    }
  }

  @Test
  fun `test tab and shift tab keep the number of the first item of a list`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", "3. first<caret>\n4. second")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("   3. first<caret>\n4. second")
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("3. first<caret>\n4. second")
    }
  }

  @Test
  fun `test tab renumbers the item when the caret is below its first line`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", "1. parent\n2. child\n   more<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("1. parent\n   1. child\n      more<caret>")
    }
  }

  @Test
  fun `test tab starts a nested list at one after a blank line`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", "1. parent\n\n2. child\n   more<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("1. parent\n\n   1. child\n      more<caret>")
    }
  }

  @Test
  fun `test shift tab keeps a paragraph line that looks like a list number`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("some.md", "- parent\n  - It happened in\n    2020.<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult("- parent\n- It happened in\n  2020.<caret>")
    }
  }

  @Test
  fun `test tab keeps the numbers around an item that starts with a nested list`(): Unit = timeoutRunBlocking {
    settings.state.renumberListsOnType = true
    myFixture.configureByText("some.md", "1. first\n2. 1. inline\n3. third\n4. moved<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult("1. first\n2. 1. inline\n3. third\n   1. moved<caret>")
    }
  }

  @Test
  fun `test tab indents a new empty item according to fixed settings`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    val content = """
        - hello
        - <caret>
    """.trimIndent()
    val expected = """
        - hello
            - <caret>
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab uses configured fixed sublist indent`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    val content = """
        - first
        - second<caret>
    """.trimIndent()
    val afterFirstTab = """
        - first
            - second<caret>
    """.trimIndent()
    val afterSecondTab = """
        - first
                - second<caret>
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(afterFirstTab)
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(afterSecondTab)
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult(afterFirstTab)
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult(content)
    }
  }

  @Test
  fun `test tab uses marker width when fixed sublist indent is disabled`(): Unit = timeoutRunBlocking {
    val content = """
        - first
        - second<caret>
    """.trimIndent()
    val expected = """
        - first
          - second<caret>
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test fixed sublist indent does not go before parent content`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    val content = """
        1000. first
        1000. second<caret>
    """.trimIndent()
    val expected = """
        1000. first
              1. second<caret>
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test repeated tab and shift tab only move the new empty unordered item`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    val content = """
        - hello<caret>
    """.trimIndent()
    val afterEnter = """
        - hello
        - <caret>
    """.trimIndent()
    val afterFirstTab = """
        - hello
            - <caret>
    """.trimIndent()
    val afterSecondTab = """
        - hello
                - <caret>
    """.trimIndent()
    val afterUnindent = """
        - hello
            - <caret>
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult(afterEnter)

      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(afterFirstTab)

      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(afterSecondTab)

      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      myFixture.checkResult(afterUnindent)
    }
  }

  private fun enableFixedSublistIndent() {
    val settings = CodeStyle.getSettings(myFixture.project)
    val indentOptions = settings.getCommonSettings(MarkdownLanguage.INSTANCE).indentOptions!!
    indentOptions.TAB_SIZE = 4
    indentOptions.CONTINUATION_INDENT_SIZE = 8
    settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java).USE_FIXED_INDENTS_FOR_SUBLISTS = true
  }

  /**
   * Checks that list item is indented with 2 tabs (4 spaces) after pressing tab 2 times.
   */
  @Test
  fun `test multiple tabs are inserted correctly`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    * Some list item
    <caret>* Some other item
    * Some
    """.trimIndent()
    // language=Markdown
    val expected = """
    * Some list item
        <caret>* Some other item
    * Some
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      repeat(2) {
        myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      }
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab at the line start indents a nested item by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    list:
    - 1
    <caret>  - 1.1
      - 1.2
    - 2
    """.trimIndent()
    // language=Markdown
    val expected = """
    list:
    - 1
    <caret>    - 1.1
      - 1.2
    - 2
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab before the marker indents a nested item by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    list:
    - 1
      <caret>- 1.1
      - 1.2
    - 2
    """.trimIndent()
    // language=Markdown
    val expected = """
    list:
    - 1
        <caret>- 1.1
      - 1.2
    - 2
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab at the line start indents an ordered item by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    1. one
    <caret>   1. one.one
       2. one.two
    2. two
    """.trimIndent()
    // language=Markdown
    val expected = """
    1. one
    <caret>      1. one.one
       2. one.two
    2. two
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab before the marker indents an ordered item by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    1. one
       <caret>1. one.one
       2. one.two
    2. two
    """.trimIndent()
    // language=Markdown
    val expected = """
    1. one
          <caret>1. one.one
       2. one.two
    2. two
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab does not indent the children of the item under the caret`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    <caret>- aaa
      - bbb
      - ccc
      - ddd
    - eee
    """.trimIndent()
    // language=Markdown
    val expected = """
    <caret>  - aaa
      - bbb
      - ccc
      - ddd
    - eee
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab at the start of a top level item indents it by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    list:
    <caret>- 1
      - 1.1
      - 1.2
      - 1.3
      - 1.4
    - 2
    - 3
    """.trimIndent()
    // language=Markdown
    val expected = """
    list:
      <caret>- 1
      - 1.1
      - 1.2
      - 1.3
      - 1.4
    - 2
    - 3
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab indents a list item inside a blockquote by a single level`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    > list:
    > - 1
    > <caret>  - 1.1
    >   - 1.2
    > - 2
    """.trimIndent()
    // language=Markdown
    val expected = """
    > list:
    > - 1
    > <caret>    - 1.1
    >   - 1.2
    > - 2
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab inside fenced code block within list item does not shift the list item`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    * First item
    * Second item
      ```
      <caret>code
      ```
    """.trimIndent()
    // language=Markdown
    val expected = """
    * First item
    * Second item
      ```
        <caret>code
      ```
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab inside indented code block within list item does not shift the list item`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    * First item
    * Second item

          <caret>code
    """.trimIndent()
    // language=Markdown
    val expected = """
    * First item
    * Second item

            <caret>code
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab inside table cell within list item does not shift the list item`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    * First item
    * Second item
      | h1 | h2 |
      |----|----|
      | <caret>a  | b  |
    """.trimIndent()
    // language=Markdown
    val expected = """
    * First item
    * Second item
      | h1 | h2 |
      |----|----|
      |     <caret>a  | b  |
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test tab inside blockquote within list item does not shift the list item`(): Unit = timeoutRunBlocking {
    // language=Markdown
    val content = """
    * First item
    * Second item
      > <caret>quoted
    """.trimIndent()
    // language=Markdown
    val expected = """
    * First item
    * Second item
      >     <caret>quoted
    """.trimIndent()
    myFixture.configureByText("some.md", content)
    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      myFixture.checkResult(expected)
    }
  }

  @Test
  fun `test selected items keep their alignment on every tab and unindent press`(): Unit = timeoutRunBlocking {
    // language=Markdown
    myFixture.configureByText("some.md", """
    list:
    - 1
      - 1.1
    <selection>  - 1.2
      - 1.3
      - 1.4</selection>
    - 2
    - 3
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      list:
      - 1
        - 1.1
          - 1.2
          - 1.3
          - 1.4
      - 2
      - 3
      """.trimIndent())

      // 1.2 cannot be nested deeper, but the group still moves by one level
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      list:
      - 1
        - 1.1
            - 1.2
            - 1.3
            - 1.4
      - 2
      - 3
      """.trimIndent())

      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      list:
      - 1
        - 1.1
              - 1.2
              - 1.3
              - 1.4
      - 2
      - 3
      """.trimIndent())

      // Shift+TAB must not unindent the unselected 1.1
      myFixture.executeAction("EditorUnindentSelection")
      // language=Markdown
      myFixture.checkResult("""
      list:
      - 1
        - 1.1
          - 1.2
          - 1.3
          - 1.4
      - 2
      - 3
      """.trimIndent())
    }
  }

  @Test
  fun `test tab with a selection does not move the children below it`(): Unit = timeoutRunBlocking {
    // language=Markdown
    myFixture.configureByText("some.md", """
    <selection>- aaa</selection>
      - bbb
      - ccc
    - ddd
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
        - aaa
        - bbb
        - ccc
      - ddd
      """.trimIndent())
    }
  }

  @Test
  fun `test tab after shift tab moves only the selected items back`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    // language=Markdown
    myFixture.configureByText("some.md", """
    * 1
        * 1.1
    <selection>        * 1.1.1
            * 1.1.2
    </selection>        * 1.1.3
        * 1.2
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myFixture.executeAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
      // language=Markdown
      myFixture.checkResult("""
      * 1
          * 1.1
          * 1.1.1
          * 1.1.2
              * 1.1.3
          * 1.2
      """.trimIndent())

      myFixture.executeAction(IdeActions.ACTION_EDITOR_TAB)
      // language=Markdown
      myFixture.checkResult("""
      * 1
          * 1.1
              * 1.1.1
              * 1.1.2
              * 1.1.3
          * 1.2
      """.trimIndent())
    }
  }

  @Test
  fun `test tab aligns selected lines below a list item to its content column`(): Unit = timeoutRunBlocking {
    enableFixedSublistIndent()
    // language=Markdown
    myFixture.configureByText("some.md", """
    - **`settings.gradle.kts`** defines the root project.

    <selection>The settings script defines the project structure:

    ```kotlin
    rootProject.name = "my-project"
        include("module-a")
    ```</selection>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      - **`settings.gradle.kts`** defines the root project.

        The settings script defines the project structure:

        ```kotlin
        rootProject.name = "my-project"
            include("module-a")
        ```
      """.trimIndent())
    }
  }

  @Test
  fun `test tab aligns selected lines below a numbered item to its content column`(): Unit = timeoutRunBlocking {
    // language=Markdown
    myFixture.configureByText("some.md", """
    1. item

    <selection>text</selection>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      1. item

         text
      """.trimIndent())
    }
  }

  @Test
  fun `test repeated tab steps through the content columns of the nested items above`(): Unit = timeoutRunBlocking {
    // language=Markdown
    myFixture.configureByText("some.md", """
    - a
      - b

    <selection>text</selection>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      - a
        - b

        text
      """.trimIndent())

      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      - a
        - b

          text
      """.trimIndent())

      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      - a
        - b

              text
      """.trimIndent())
    }
  }

  @Test
  fun `test tab aligns selected lines inside a blockquote to the item above`(): Unit = timeoutRunBlocking {
    // language=Markdown
    myFixture.configureByText("some.md", """
    > * item
    >
    <selection>> ```
    > code
    > ```</selection>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      indentSelection()
      // language=Markdown
      myFixture.checkResult("""
      > * item
      >
      >   ```
      >   code
      >   ```
      """.trimIndent())
    }
  }

  @RequiresEdt
  private fun indentSelection() {
    myFixture.executeAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
  }
}
