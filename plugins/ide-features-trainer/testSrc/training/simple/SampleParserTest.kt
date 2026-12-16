/*
 * Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package training.simple

import com.intellij.openapi.util.text.StringUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import training.dsl.parseLessonSample

class SampleParserTest {
  @Test
  fun testStartCaretTag1() {
    val sample = parseLessonSample("hello <caret>world")
    assertSameLines("hello world", sample.text)
    assertSame(6, sample.startOffset)
  }

  @Test
  fun testStartCaretTag2() {
    val sample = parseLessonSample("<caret>At the start")
    assertSameLines("At the start", sample.text)
    assertSame(0, sample.startOffset)
  }

  @Test
  fun testStartCaretTag3() {
    val sample = parseLessonSample("In the end<caret>")
    assertSameLines("In the end", sample.text)
    assertSame(10, sample.startOffset)
  }

  @Test
  fun testSelectTag() {
    val sample = parseLessonSample("""
      hello <select>world
      next </select>line
    """.trimIndent())
    assertSameLines("""
      hello world
      next line
    """.trimIndent(), sample.text)
    assertNotNull(sample.selection)
    assertSame(17, sample.startOffset)
    assertSame(6, sample.selection?.first ?: -1)
    assertSame(17, sample.selection?.second ?: -1)
  }

  @Test
  fun testMultipleTags() {
    val sample = parseLessonSample("a <caret id=2/>bb <select id=1>ccc</select> dddd <caret>eee")
    assertSameLines("a bb ccc dddd eee", sample.text)
    assertEquals(14, sample.startOffset)
    assertEquals(Pair(5, 8), sample.getPosition(1).selection)
    assertEquals(2, sample.getPosition(2).startOffset)
  }

  @Test
  fun testNoCaret() {
    val sample = parseLessonSample("hello world")
    assertSame(0, sample.startOffset)
  }

  private fun assertSameLines(expected: String, actual: String) {
    assertEquals(StringUtil.convertLineSeparators(expected.trim()), StringUtil.convertLineSeparators(actual.trim()))
  }
}
