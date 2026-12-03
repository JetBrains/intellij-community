// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.formatting

import com.intellij.psi.formatter.CompositeWhiteSpaceFormattingStrategy
import com.intellij.psi.formatter.StaticSymbolWhiteSpaceDefinitionStrategy
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CompositeWhiteSpaceStrategyTest {

  private lateinit var myStrategy: CompositeWhiteSpaceFormattingStrategy

  @BeforeEach
  fun setUp() {
    myStrategy = CompositeWhiteSpaceFormattingStrategy(listOf(
      StaticSymbolWhiteSpaceDefinitionStrategy('a', 'c'),
      StaticSymbolWhiteSpaceDefinitionStrategy('a', 'b')
    ))
  }

  @Test
  fun failOnTheFirstSymbol() {
    Assertions.assertSame(0, myStrategy.check("daaaaa", 0, 2))
    Assertions.assertSame(1, myStrategy.check("adaaaa", 1, 2))
  }

  @Test
  fun failInTheMiddle() {
    Assertions.assertSame(1, myStrategy.check("adbc", 0, 3))
    Assertions.assertSame(4, myStrategy.check("cabcdcb", 1, 5))
  }

  @Test
  fun failOnTheLastSymbol() {
    Assertions.assertSame(2, myStrategy.check("aad", 0, 3))
    Assertions.assertSame(3, myStrategy.check("caadabd", 1, 4))
  }

  @Test
  fun successfulMatch() {
    Assertions.assertSame(3, myStrategy.check("aca", 0, 3))
    Assertions.assertSame(4, myStrategy.check("babcbda", 1, 4))
  }
}