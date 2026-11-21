// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.tree

import com.intellij.lang.Language
import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.TimeUnit

/**
 * Checks the `int` index of [IElementType] and the deprecated `short` pair beside it.
 */
@TestApplication
internal class ElementTypeRegistryIndexTest {
  @Test
  fun registryIndexEqualsIndexBelowShortRange() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = IElementType("probe", Language.ANY)
      @Suppress("DEPRECATION")
      assertThat(type.registryIndex).isEqualTo(type.index.toInt())
      assertThat(type.registryIndex).isEqualTo(IElementType.getAllocatedTypesCount() - 1)
    }
  }

  @Test
  fun findIntAndFindShortAgree() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = IElementType("probe", Language.ANY)
      assertThat(IElementType.find(type.registryIndex)).isSameAs(type)
      @Suppress("DEPRECATION")
      assertThat(IElementType.find(type.registryIndex.toShort())).isSameAs(type)
    }
  }

  @Test
  fun findShortReadsItsArgumentUnsigned() {
    val e = assertThrows<IndexOutOfBoundsException> {
      @Suppress("DEPRECATION")
      IElementType.find((-1).toShort())
    }
    assertThat(e.message).contains("65535")
  }

  @Test
  fun firstTokenIndexIsOne() {
    val first: Int = IElementType.FIRST_TOKEN_INDEX
    assertThat(first).isEqualTo(1)
    val old = IElementType.push(IElementType.EMPTY_ARRAY)
    IElementType.push(arrayOf(old[0]))
    try {
      val type = IElementType("probe", Language.ANY)
      assertThat(type.registryIndex).isEqualTo(first)
      assertThat(IElementType.find(first)).isSameAs(type)
    }
    finally {
      IElementType.push(old)
    }
  }

  @Test
  fun unregisteredTypeKeepsMinusOne() {
    val type = object : IElementType("u", Language.ANY, false) {}
    assertThat(type.registryIndex).isEqualTo(-1)
    @Suppress("DEPRECATION")
    assertThat(type.index).isEqualTo((-1).toShort())
  }

  @Test
  fun registersAboveShortRange() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      assertThat(type.registryIndex).isEqualTo(40_000)
      assertThat(IElementType.find(40_000)).isSameAs(type)
      @Suppress("DEPRECATION")
      assertThat(type.index).isEqualTo(40_000.toShort())
      @Suppress("DEPRECATION")
      assertThat(IElementType.find(type.index)).isSameAs(type)
      assertThat(IElementType.getAllocatedTypesCount()).isEqualTo(40_001)
    }
  }

  @Test
  fun findShortRoundTripsTo65535() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = ElementTypeRegistryTestUtil.registerUpTo(65_535)
      @Suppress("DEPRECATION")
      assertThat(IElementType.find((-1).toShort())).isSameAs(type)
      assertThat(IElementType.find(65_535)).isSameAs(type)
    }
  }

  @Test
  fun typeOfAnotherThreadStaysRegisteredAfterTheWindow() {
    var foreign: IElementType? = null
    val thread = Thread { foreign = IElementType("foreign", Language.ANY) }
    ElementTypeRegistryTestUtil.inRegistryWindow {
      ElementTypeRegistryTestUtil.registerUpTo(40_000)
      thread.start()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
      while (thread.state != Thread.State.BLOCKED && thread.state != Thread.State.TERMINATED && System.nanoTime() < deadline) {
        Thread.onSpinWait()
      }
    }
    thread.join(TimeUnit.SECONDS.toMillis(30))
    val type = foreign!!
    assertThat(type.registryIndex).isLessThan(40_000)
    assertThat(IElementType.find(type.registryIndex)).isSameAs(type)
  }

  @Test
  fun tokenSetHoldsHighIndex() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val a = IElementType("low", Language.ANY)
      val b = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      val set = TokenSet.create(a, b)
      assertThat(set.contains(a)).isTrue()
      assertThat(set.contains(b)).isTrue()
      assertThat(set.types).containsExactly(a, b)

      val or = TokenSet.orSet(TokenSet.create(a), TokenSet.create(b))
      assertThat(or.contains(a)).isTrue()
      assertThat(or.contains(b)).isTrue()

      val andNot = TokenSet.andNot(set, TokenSet.create(a))
      assertThat(andNot.contains(b)).isTrue()
      assertThat(andNot.contains(a)).isFalse()

      val and = TokenSet.andSet(set, TokenSet.create(b))
      assertThat(and.contains(b)).isTrue()
      assertThat(and.contains(a)).isFalse()
    }
  }
}
