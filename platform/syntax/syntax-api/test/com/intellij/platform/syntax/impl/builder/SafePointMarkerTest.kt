// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.syntax.impl.builder

import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.TokenList
import com.intellij.platform.syntax.parser.SafePointStop
import com.intellij.platform.syntax.parser.SyntaxTreeBuilder
import com.intellij.platform.syntax.parser.SyntaxTreeBuilderFactory
import com.intellij.platform.syntax.parser.prepareProduction
import com.intellij.platform.syntax.syntaxElementTypeSetOf
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stop of [SyntaxTreeBuilder.markSafePoint]: a yes of [SafePointStop] ends the text. */
class SafePointMarkerTest {
  private val word = SyntaxElementType("WORD")
  private val space = SyntaxElementType("SPACE")
  private val root = SyntaxElementType("ROOT")
  private val item = SyntaxElementType("ITEM")

  /** The tokens of `a b c`: a word, a space, a word, a space, a word. */
  private fun builder(stop: SafePointStop? = null): SyntaxTreeBuilder {
    val text = "a b c"
    val tokens = TokenList(
      lexStarts = intArrayOf(0, 1, 2, 3, 4, 5),
      lexTypes = arrayOf(word, space, word, space, word, word),
      tokenCount = 5,
      tokenizedText = text,
    )
    return SyntaxTreeBuilderFactory.builder(text, tokens, syntaxElementTypeSetOf(space), syntaxElementTypeSetOf())
      .withSafePointStop(stop)
      .build()
  }

  /** The item loop of a parser: a safe point and an item per word. */
  private fun parseItems(b: SyntaxTreeBuilder) {
    val rootMarker = b.mark()
    while (true) {
      b.markSafePoint()
      if (b.eof()) break
      val itemMarker = b.mark()
      b.advanceLexer()
      itemMarker.done(item)
    }
    rootMarker.done(root)
  }

  @Test
  fun testStopEndsTheTextAtTheSafePointAfterTheWhitespace() {
    val asked = mutableListOf<Int>()
    val b = builder { offset -> asked.add(offset); offset == 2 }
    parseItems(b)
    assertEquals(listOf(0, 2), asked, "the builder asks after the whitespace, and not after the stop")
    assertTrue(b.eof())
    assertNull(b.tokenType)
    assertEquals(2, b.currentOffset)
    val markers = prepareProduction(b).productionMarkers
    assertEquals(4, markers.size, "the root and one item")
    assertEquals(2, markers.getMarker(0).getEndOffset(), "the root ends at the stop")
  }

  @Test
  fun testRollbackKeepsTheStop() {
    val b = builder { offset -> offset == 2 }
    val rootMarker = b.mark()
    b.advanceLexer()
    val attempt = b.mark()
    b.markSafePoint()
    assertTrue(b.eof())
    attempt.rollbackTo()
    assertTrue(b.eof(), "a rollback to the point before the stop keeps the end")
    rootMarker.done(root)
    assertEquals(2, prepareProduction(b).productionMarkers.getMarker(0).getEndOffset())
  }

  @Test
  fun testNoStopAtTheEndOfTheText() {
    val asked = mutableListOf<Int>()
    val b = builder { offset -> asked.add(offset); offset == 5 }
    parseItems(b)
    assertEquals(listOf(0, 2, 4), asked, "the builder does not ask at the end of the text")
    assertEquals(5, prepareProduction(b).productionMarkers.getMarker(0).getEndOffset())
  }

  @Test
  fun testSafePointWithoutStopDoesNothing() {
    val b = builder()
    parseItems(b)
    assertEquals(8, prepareProduction(b).productionMarkers.size, "the root and three items")
  }
}
