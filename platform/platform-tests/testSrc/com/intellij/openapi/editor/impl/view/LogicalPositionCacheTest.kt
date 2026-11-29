// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.EditorModelFixture.Companion.SURROGATE_PAIR
import com.intellij.openapi.editor.impl.EditorTextFieldRendererDocument
import com.intellij.openapi.editor.impl.EditorViewAccessor
import com.intellij.openapi.editor.impl.editorModelFixture
import com.intellij.openapi.editor.impl.event.DocumentEventImpl
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
class LogicalPositionCacheTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  @Test
  fun `test empty document and out of range positions`(): Unit = fixture.runTest {
    initText("")
    assertOffset(line=0, column=10, expectedOffset=0)
    assertOffset(line=10, column=0, expectedOffset=0)
    assertLogicalPosition(offset=-1, expectedLine=0, expectedColumn=0)
    assertLogicalPosition(offset=0, expectedLine=0, expectedColumn=0)
    checkConsistency()
  }

  @Test
  fun `test simple multiline text conversions`(): Unit = fixture.runTest {
    initText("ab\ncde\n")

    assertLogicalPosition(offset=0, expectedLine=0, expectedColumn=0)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=2)
    assertLogicalPosition(offset=3, expectedLine=1, expectedColumn=0)
    assertLogicalPosition(offset=6, expectedLine=1, expectedColumn=3)
    assertLogicalPosition(offset=7, expectedLine=2, expectedColumn=0)

    assertOffset(line=0, column=0, expectedOffset=0)
    assertOffset(line=0, column=2, expectedOffset=2)
    assertOffset(line=1, column=0, expectedOffset=3)
    assertOffset(line=1, column=3, expectedOffset=6)
    assertOffset(line=2, column=0, expectedOffset=7)
    checkConsistency()
  }

  @Test
  fun `test tabs and surrogate pairs`(): Unit = fixture.runTest {
    initText("a\t${SURROGATE_PAIR}b")

    val tabSize = currentTabSize()
    assertLogicalPosition(offset=0, expectedLine=0, expectedColumn=0)
    assertLogicalPosition(offset=1, expectedLine=0, expectedColumn=1)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=tabSize)
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=tabSize)
    assertLogicalPosition(offset=4, expectedLine=0, expectedColumn=tabSize+1)
    assertLogicalPosition(offset=5, expectedLine=0, expectedColumn=tabSize+2)

    assertOffset(line=0, column=0,         expectedOffset=0)
    assertOffset(line=0, column=1,         expectedOffset=1)
    assertOffset(line=0, column=tabSize-1, expectedOffset=1)
    assertOffset(line=0, column=tabSize,   expectedOffset=2)
    assertOffset(line=0, column=tabSize+1, expectedOffset=4)
    assertOffset(line=0, column=tabSize+2, expectedOffset=5)
    checkConsistency()
  }

  @Test
  fun `test tabs`(): Unit = fixture.runTest {
    initText("a\tb")

    val tabSize = currentTabSize()
    assertLogicalPosition(offset=0, expectedLine=0, expectedColumn=0)
    assertLogicalPosition(offset=1, expectedLine=0, expectedColumn=1)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=tabSize)
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=tabSize+1)

    assertOffset(line=0, column=0,         expectedOffset=0)
    assertOffset(line=0, column=1,         expectedOffset=1)
    assertOffset(line=0, column=tabSize-1, expectedOffset=1)
    assertOffset(line=0, column=tabSize,   expectedOffset=2)
    assertOffset(line=0, column=tabSize+1, expectedOffset=3)
    checkConsistency()
  }

  @Test
  fun `test surrogate pairs`(): Unit = fixture.runTest {
    initText("a${SURROGATE_PAIR}b")

    assertLogicalPosition(offset=0, expectedLine=0, expectedColumn=0)
    assertLogicalPosition(offset=1, expectedLine=0, expectedColumn=1)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=1)
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=2)
    assertLogicalPosition(offset=4, expectedLine=0, expectedColumn=3)

    assertOffset(line=0, column=0, expectedOffset=0)
    assertOffset(line=0, column=1, expectedOffset=1)
    assertOffset(line=0, column=2, expectedOffset=3)
    assertOffset(line=0, column=3, expectedOffset=4)
    checkConsistency()
  }

  @Test
  fun `test long line uses cached anchors`(): Unit = fixture.runTest {
    initText("x".repeat(1024) + "\t" + SURROGATE_PAIR + "z")

    val tabSize = currentTabSize()
    assertLogicalPosition(offset=1024, expectedLine=0, expectedColumn=1024)
    assertLogicalPosition(offset=1025, expectedLine=0, expectedColumn=1024+tabSize)
    assertLogicalPosition(offset=1026, expectedLine=0, expectedColumn=1024+tabSize)
    assertLogicalPosition(offset=1027, expectedLine=0, expectedColumn=1025+tabSize)
    assertLogicalPosition(offset=1028, expectedLine=0, expectedColumn=1026+tabSize)

    assertOffset(line=0, column=1024,           expectedOffset=1024)
    assertOffset(line=0, column=1024+tabSize-1, expectedOffset=1024)
    assertOffset(line=0, column=1024+tabSize,   expectedOffset=1025)
    assertOffset(line=0, column=1025+tabSize,   expectedOffset=1027)
    assertOffset(line=0, column=1026+tabSize,   expectedOffset=1028)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated after replacing trivial line with tab`(): Unit = fixture.runTest {
    initText("abcdef")
    assertOffset(line=0, column=3, expectedOffset=3)
    runWriteCommand {
      editor.document.replaceString(1, 3, "\t")
    }
    val tabSize = currentTabSize()
    assertLogicalPosition(offset=editor.document.textLength, expectedLine=0, expectedColumn=tabSize+3)
    assertOffset(line=0, column=tabSize+1, expectedOffset=3)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated when replacement contains tab in the middle`(): Unit = fixture.runTest {
    initText("abcdef")
    editor.settings.setTabSize(4)
    assertOffset(line=0, column=3, expectedOffset=3)
    runWriteCommand {
      editor.document.replaceString(1, 5, "x\ty")
    }
    assertOffset(line=0, column=4, expectedOffset=3)
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache preserves trivial inserted lines`(): Unit = fixture.runTest {
    val firstLine = "before\n"
    initText("${firstLine}after")
    assertOffset(line=0, column=3, expectedOffset=3)
    assertOffset(line=1, column=2, expectedOffset= firstLine.length+2)
    assertLogicalPosition(offset=firstLine.length+2, expectedLine=1, expectedColumn=2)
    runWriteCommand {
      editor.document.insertString("before".length, "\nplain")
    }
    assertOffset(line=0, column=3, expectedOffset=3)
    assertOffset(line=1, column=4, expectedOffset=firstLine.length+4)
    assertOffset(line=2, column=2, expectedOffset="${firstLine}plain\n".length+2)
    assertLogicalPosition(offset="${firstLine}plain\n".length+2, expectedLine=2, expectedColumn=2)
    checkConsistency()
  }

  @Test
  fun `test cache invalidates inserted line when simple newline exposes tab suffix`(): Unit = fixture.runTest {
    initText("a\tb")
    editor.settings.setTabSize(4)
    assertOffset(line=0, column=4, expectedOffset=2)
    runWriteCommand {
      editor.document.insertString(1, "\n")
    }
    assertOffset(line=1, column=4, expectedOffset=3)
    assertLogicalPosition(offset=3, expectedLine=1, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache stays consistent when simple newline follows tab prefix`(): Unit = fixture.runTest {
    initText("a\tb")
    editor.settings.setTabSize(4)
    assertOffset(line=0, column=4, expectedOffset=2)
    runWriteCommand {
      editor.document.insertString(2, "\n")
    }
    assertOffset(line=0, column=4, expectedOffset=2)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache invalidates merged line when deleted separator exposes following tab line`(): Unit = fixture.runTest {
    initText("aa\n\tbb")
    editor.settings.setTabSize(4)
    assertOffset(line=1, column=4, expectedOffset=4)
    runWriteCommand {
      editor.document.deleteString("aa".length, "aa\n".length)
    }
    assertOffset(line=0, column=4, expectedOffset=3)
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache stays consistent when deleted separator follows tab line`(): Unit = fixture.runTest {
    initText("a\t\nbb")
    editor.settings.setTabSize(4)
    assertOffset(line=0, column=4, expectedOffset=2)
    runWriteCommand {
      editor.document.deleteString("a\t".length, "a\t\n".length)
    }
    assertOffset(line=0, column=4, expectedOffset=2)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache invalidates inserted line when simple replacement exposes tab suffix on upper bound`(): Unit = fixture.runTest {
    val replacement = "\nplain\n"
    initText("aa\nbb\tcc\nzz")
    editor.settings.setTabSize(4)
    assertOffset(line=1, column=4, expectedOffset=6)
    runWriteCommand {
      editor.document.replaceString(1, "aa\nbb".length, replacement)
    }
    assertOffset(line=2, column=4, expectedOffset="a\nplain\n".length + 1)
    assertLogicalPosition(offset="a\nplain\n".length + 1, expectedLine=2, expectedColumn=4)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated after removing lines`(): Unit = fixture.runTest {
    val twoLines = "first\nsecond\n"
    initText(twoLines + "third")
    assertOffset(line=2, column=2, expectedOffset=twoLines.length+2)
    runWriteCommand {
      editor.document.deleteString("first\n".length, twoLines.length)
    }
    assertLogicalPosition("first\n".length + 2, expectedLine=1, expectedColumn=2)
    assertOffset(line=1, column=2, expectedOffset= "first\n".length + 2)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated after replacing many lines with one line`(): Unit = fixture.runTest {
    val text = buildString {
      repeat(6001) {
        if (it > 0) append('\n')
        append("line").append(it)
      }
    }
    initText(text)
    val lastLineStart = text.lastIndexOf('\n') + 1
    assertOffset(line=6000, column=4, expectedOffset=lastLineStart+4)
    runWriteCommand {
      editor.document.setText("single")
    }
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=3)
    assertOffset(line=0, column=4, expectedOffset=4)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated after deleting many middle lines before cached tail`(): Unit = fixture.runTest {
    val prefix = "prefix\n"
    val removed = buildString {
      repeat(6000) {
        append("remove").append(it).append('\n')
      }
    }
    val bridge = "bridge\n"
    val tail = "tail\tvalue"
    initText(prefix + removed + bridge + tail)
    editor.settings.setTabSize(4)
    val oldTailStart = prefix.length + removed.length + bridge.length
    assertOffset(line=6002, column=8, expectedOffset=oldTailStart+5)
    runWriteCommand {
      editor.document.deleteString(prefix.length, prefix.length + removed.length)
    }
    val newTailStart = prefix.length + bridge.length
    assertOffset(line=2, column=8, expectedOffset=newTailStart+5)
    assertLogicalPosition(offset=newTailStart+5, expectedLine=2, expectedColumn=8)
    checkConsistency()
  }

  @Test
  fun `test cache preserves trivial line after deleting line separator`(): Unit = fixture.runTest {
    initText("ab\ncd")
    assertOffset(line=0, column=1, expectedOffset=1)
    assertOffset(line=1, column=1, expectedOffset=4)
    runWriteCommand {
      editor.document.deleteString("ab".length, "ab\n".length)
    }
    assertLogicalPosition(offset=3, expectedLine=0, expectedColumn=3)
    assertOffset(line=0, column=3, expectedOffset=3)
    checkConsistency()
  }

  @Test
  fun `test cache is invalidated after tab size change`(): Unit = fixture.runTest {
    initText("a\tb")
    editor.settings.setTabSize(4)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=4)
    editor.settings.setTabSize(8)
    assertOffset(line=0, column=7, expectedOffset=1)
    assertOffset(line=0, column=8, expectedOffset=2)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=8)
    checkConsistency()
  }

  @Test
  fun `test whole text replacement restores caret using current document`(): Unit = fixture.runTest {
    initText("a\tb\nsame")
    editor.settings.setTabSize(4)
    editor.caretModel.moveToLogicalPosition(LogicalPosition(0, 4))
    assertEquals(2, editor.caretModel.offset)
    runWriteCommand {
      editor.document.setText("abcd\nsame")
    }
    assertEquals(4, editor.caretModel.offset)
    checkConsistency()
  }

  @Test
  fun `test forced reset reads text changed without events`(): Unit = fixture.runTest {
    val document = EditorTextFieldRendererDocument()
    val editorFactory = EditorFactory.getInstance()
    val rendererEditor = editorFactory.createViewer(document) as EditorImpl
    try {
      document.setText("abc\ndef")
      rendererEditor.resetSizes()
      assertEquals(LogicalPosition(1, 2), rendererEditor.offsetToLogicalPosition(6))
      assertEquals(6, rendererEditor.logicalPositionToOffset(LogicalPosition(1, 2)))
      EditorViewAccessor.getView(rendererEditor).logicalPositionCache.validateState()

      document.setText("x")
      rendererEditor.resetSizes()
      assertEquals(LogicalPosition(0, 1), rendererEditor.offsetToLogicalPosition(1))
      assertEquals(1, rendererEditor.logicalPositionToOffset(LogicalPosition(1, 2)))
      EditorViewAccessor.getView(rendererEditor).logicalPositionCache.validateState()
    }
    finally {
      editorFactory.releaseEditor(rendererEditor)
    }
  }

  @Test
  fun `a change that does not match the cache rebuilds the cache`(): Unit = fixture.runTest {
    initText("a\tb\nplain")
    editor.settings.setTabSize(4)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=4)
    val document = editor.document
    val unappliedInsert = DocumentEventImpl(
      document,
      0,
      "",
      "xyz",
      document.modificationStamp,
      false,
      0,
      0,
      0,
      document.textLength,
    )
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      EditorViewAccessor.getView(editor).logicalPositionCache.documentChanged(unappliedInsert)
    }
    assertInstanceOf(IllegalArgumentException::class.java, error)
    assertLogicalPosition(offset=2, expectedLine=0, expectedColumn=4)
    checkConsistency()
  }

  private fun assertOffset(line: Int, column: Int, expectedOffset: Int) {
    val actual = fixture.editor.logicalPositionToOffset(LogicalPosition(line, column))
    assertEquals(expectedOffset, actual)
  }

  private fun assertLogicalPosition(offset: Int, expectedLine: Int, expectedColumn: Int) {
    val expected = LogicalPosition(expectedLine, expectedColumn)
    val actual = fixture.editor.offsetToLogicalPosition(offset)
    assertEquals(expected, actual)
  }

  private fun currentTabSize(): Int {
    return EditorViewAccessor.getView(fixture.editor).tabSize
  }

  private fun checkConsistency() {
    EditorViewAccessor.getView(fixture.editor).logicalPositionCache.validateState()
  }
}
