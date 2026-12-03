// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.copy

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.yaml.YAMLFileType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.datatransfer.DataFlavor

@TestApplication
class YAMLCopyTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testSimpleCopy() { // just general simple case
    val source = """
      someKey: just <selection>hello</selection> world
    """.trimIndent()
    val expected = "hello"
    doTest(source, expected)
  }

  @Test
  fun testNoAdjustOnSameLine() {
    val source = """
      object:
        <selection>someKey</selection>: just hello world
        otherKey: other value
    """.trimIndent()
    val expected = "someKey"
    doTest(source, expected)
  }

  @Test
  fun testNoAdjustOnSameLineUpToTheEnd() {
    val source = """
      object:
        <selection>someKey: just hello world</selection>
        otherKey: other value
    """.trimIndent()
    val expected = "someKey: just hello world"
    doTest(source, expected)
  }

  @Test
  fun testNoAdjustOnSameLineInFileEnd() {
    val source = """
      object:
        someKey: just hello world
        <selection>otherKey: other value</selection>
    """.trimIndent()
    val expected = "otherKey: other value"
    doTest(source, expected)
  }

  @Test
  fun testNoAdjustAcrossMapBorder() { // let's leave this copy action as it is
    val source = """
      someKey:
        <selection>key1: value 1
        key2: value 2
      anotherKey: some value</selection>
    """.trimIndent()
    val expected = """
      |key1: value 1
      |  key2: value 2
      |anotherKey: some value
    """.trimMargin()
    doTest(source, expected)
  }

  @Test
  fun testCopySubMap() {
    val source = """
      someKey:
        <selection>key1: value 1
        key2: value 2</selection>
        key3: value 3
    """.trimIndent()
    val expected = """
      |  key1: value 1
      |  key2: value 2
    """.trimMargin()
    doTest(source, expected)
  }

  @Test
  fun testCopyEndOfMap() {
    val source = """
      |someKey:
      |  <selection>key1: value 1
      |  key2: value 2
      |
      |</selection>
    """.trimMargin()
    val expected = """
      |  key1: value 1
      |  key2: value 2
      |
      |
    """.trimMargin()
    doTest(source, expected)
  }

  @Test
  fun testSubsequence() {
    val source = """
      |someKey:
      |  - item 1
      |  <selection>- item 2
      |  - item 3
      |
      |</selection>
    """.trimMargin()
    val expected = """
      |  - item 2
      |  - item 3
      |
      |
    """.trimMargin()
    doTest(source, expected)
  }

  @Test
  fun testCopyInlinedMap() {
    val source = """
      someKey:
        - <selection>key1: value 1
          key2: value 2</selection>
          key3: value 3
    """.trimIndent()
    val expected = """
      |    key1: value 1
      |    key2: value 2
    """.trimMargin()
    doTest(source, expected)
  }

  @Test
  fun testCopyInlinedSequence() {
    val source = """
      someKey:
        - <selection>- item 1
          - item 2</selection>
          - item 3
    """.trimIndent()
    val expected = """
      |    - item 1
      |    - item 2
    """.trimMargin()
    doTest(source, expected)
  }

  private fun doTest(source: String, expected: String) {
    myFixture.configureByText(YAMLFileType.YML, source)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_COPY)
    val contents = CopyPasteManager.getInstance().contents ?: error("No content after copy")
    val resultText = contents.getTransferData(DataFlavor.stringFlavor) as String
    assertEquals(expected, resultText)
  }
}
