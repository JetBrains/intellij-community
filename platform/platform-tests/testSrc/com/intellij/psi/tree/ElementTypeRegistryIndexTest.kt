// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.tree

import com.intellij.lang.Language
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Checks the `int` index of [IElementType] and the deprecated `short` pair beside it.
 */
@TestApplication
internal class ElementTypeRegistryIndexTest {
  @Test
  fun registryIndexEqualsIndexBelowShortRange() {
    inRegistryWindow {
      val type = IElementType("probe", Language.ANY)
      @Suppress("DEPRECATION")
      assertThat(type.registryIndex).isEqualTo(type.index.toInt())
      assertThat(type.registryIndex).isEqualTo(IElementType.getAllocatedTypesCount() - 1)
    }
  }

  @Test
  fun findIntAndFindShortAgree() {
    inRegistryWindow {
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

  private inline fun inRegistryWindow(body: () -> Unit) {
    val old = IElementType.push(IElementType.EMPTY_ARRAY)
    IElementType.push(old.copyOf())
    try {
      body()
    }
    finally {
      IElementType.push(old)
    }
  }
}
