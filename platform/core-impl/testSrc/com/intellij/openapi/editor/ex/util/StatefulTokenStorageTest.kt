// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lang.Language
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks [StatefulTokenStorage].
 */
@TestApplication
internal class StatefulTokenStorageTest {
  private val storage = StatefulTokenStorage()

  @Test
  fun `a datum keeps the index, the state and the flag`() {
    for (index in INDICES) {
      for (state in STATES) {
        for (restartable in listOf(true, false)) {
          val data = StatefulTokenStorage.pack(index, state, restartable)
          val case = "index $index, state $state, restartable $restartable"
          assertThat(storage.unpackTokenIndex(data)).describedAs(case).isEqualTo(index)
          assertThat(storage.unpackState(data)).describedAs(case).isEqualTo(state)
          assertThat(storage.unpackRestartable(data)).describedAs(case).isEqualTo(restartable)
        }
      }
    }
  }

  @Test
  fun `a negative index gives no index and keeps the state and the flag`() {
    for (state in STATES) {
      for (restartable in listOf(true, false)) {
        val data = StatefulTokenStorage.pack(-1, state, restartable)
        assertThat(storage.unpackTokenIndex(data)).isEqualTo(-1)
        assertThat(storage.unpackToken(data)).isSameAs(TokenType.BAD_CHARACTER)
        assertThat(storage.unpackState(data)).isEqualTo(state)
        assertThat(storage.unpackRestartable(data)).isEqualTo(restartable)
      }
    }
  }

  @Test
  fun `the legacy view keeps the low 16 bits of the index and of the state`() {
    for (state in STATES) {
      val legacy = storage.toLegacyData(StatefulTokenStorage.pack(70_000, state, true))
      assertThat(legacy and 0xFFFF).isEqualTo(4464)
      assertThat(legacy ushr 16).isEqualTo(state and 0xFFFF)
    }
  }

  @Test
  fun `the legacy view of a small datum comes back`() {
    val data = StatefulTokenStorage.pack(5, 7, true)
    assertThat(storage.fromLegacyData(storage.toLegacyData(data))).isEqualTo(data)
  }

  @Test
  fun `the legacy view of no index comes back as no index`() {
    val data = StatefulTokenStorage.pack(-1, 7, true)
    val back = storage.fromLegacyData(storage.toLegacyData(data))
    assertThat(back).isEqualTo(data)
    assertThat(storage.unpackToken(back)).isSameAs(TokenType.BAD_CHARACTER)
  }

  @Test
  fun `the legacy view has no restartable flag`() {
    val data = StatefulTokenStorage.pack(5, 7, false)
    assertThat(storage.fromLegacyData(storage.toLegacyData(data))).isEqualTo(StatefulTokenStorage.pack(5, 7, true))
  }

  @Test
  fun `a legacy datum of the deprecated setElementAt comes back`() {
    val segments = SegmentArrayWithData(storage)
    val data = StatefulTokenStorage.pack(5, 7, true)
    @Suppress("DEPRECATION")
    segments.setElementAt(0, 0, 1, storage.toLegacyData(data))
    assertThat(segments.getSegmentTokenData(0)).isEqualTo(data)
    @Suppress("DEPRECATION")
    assertThat(segments.getSegmentData(0)).isEqualTo(storage.toLegacyData(data))
  }

  @Test
  fun `a registered token type comes back`() {
    for (restartable in listOf(true, false)) {
      val data = storage.packTokenData(TOKEN_TYPE, 70_000, restartable)
      assertThat(storage.unpackToken(data)).isSameAs(TOKEN_TYPE)
      assertThat(storage.unpackTokenIndex(data)).isEqualTo(TOKEN_TYPE.registryIndex)
      assertThat(storage.unpackState(data)).isEqualTo(70_000)
      assertThat(storage.unpackRestartable(data)).isEqualTo(restartable)
    }
  }

  @Test
  fun `a type above 32 767 comes back`() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val tokenType = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      for (restartable in listOf(true, false)) {
        val data = storage.packTokenData(tokenType, 70_000, restartable)
        assertThat(storage.unpackToken(data)).isSameAs(tokenType)
        assertThat(storage.unpackTokenIndex(data)).isEqualTo(40_000)
        assertThat(storage.unpackState(data)).isEqualTo(70_000)
      }
    }
  }

  @Test
  fun `an unregistered token type logs one error and gives the bad character`() {
    val unregistered = newUnregisteredType()
    var data = 0L
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      data = storage.packTokenData(unregistered, -70_000, false)
      storage.packTokenData(unregistered, 0, true)
    }
    assertThat(error).hasMessageContaining("is not registered")
    assertThat(storage.unpackToken(data)).isSameAs(TokenType.BAD_CHARACTER)
    assertThat(storage.unpackTokenIndex(data)).isEqualTo(-1)
    assertThat(storage.unpackState(data)).isEqualTo(-70_000)
    assertThat(storage.unpackRestartable(data)).isFalse()
  }

  @Test
  fun `the int pair of Better Highlights gives the token type`() {
    val segments = SegmentArrayWithData(storage)
    segments.setElementAt(0, 0, 1, storage.packTokenData(TOKEN_TYPE, 7, false))
    segments.setElementAt(1, 1, 2, storage.packTokenData(TOKEN_TYPE, 7, true))
    for (i in 0..1) {
      @Suppress("DEPRECATION")
      assertThat(segments.unpackTokenFromData(segments.getSegmentData(i))).describedAs("segment %d", i).isSameAs(TOKEN_TYPE)
    }
  }

  @Test
  fun `the segment operations keep each datum`() {
    assertSegmentOperationsKeepData(storage, listOf(
      StatefulTokenStorage.pack(70_000, 70_000, true),
      StatefulTokenStorage.pack(5, -1, false),
      StatefulTokenStorage.pack(65_536, Int.MIN_VALUE, true),
      StatefulTokenStorage.pack(-1, Int.MAX_VALUE, false),
    ))
  }

  @Test
  fun `a compact datum comes back`() {
    for (index in INDICES + listOf(-1, 32_766)) {
      for (state in STATES + listOf(1, 32_767, -32_768, 32_768)) {
        for (restartable in listOf(true, false)) {
          val data = StatefulTokenStorage.pack(index, state, restartable)
          val fits = index in 0..32_767 && state.toShort().toInt() == state
          val case = "index $index, state $state, restartable $restartable"
          assertThat(StatefulTokenStorage.fitsCompact(data)).describedAs(case).isEqualTo(fits)
          if (fits) {
            assertThat(StatefulTokenStorage.expand(StatefulTokenStorage.compact(data))).describedAs(case).isEqualTo(data)
          }
        }
      }
    }
  }

  @Test
  fun `the storage widens at the first datum that does not fit`() {
    val narrow = listOf(StatefulTokenStorage.pack(5, 7, true), StatefulTokenStorage.pack(32_767, -32_768, false),
                        StatefulTokenStorage.pack(0, 32_767, true))
    for (wide in listOf(StatefulTokenStorage.pack(32_768, 0, true), StatefulTokenStorage.pack(5, 32_768, false),
                        StatefulTokenStorage.pack(-1, 0, true))) {
      assertNarrowDataWidenOnce(StatefulTokenStorage(), narrow, wide) { (it as StatefulTokenStorage).isCompact }
    }
  }

  private companion object {
    val INDICES = listOf(0, 1, 32_767, 32_768, 65_535, 65_536, 2_147_483_646)
    val STATES = listOf(0, -1, 65_535, 65_536, Int.MIN_VALUE, Int.MAX_VALUE)
    val TOKEN_TYPE = IElementType("STATEFUL_TOKEN_STORAGE_TEST", Language.ANY)
    val counter = AtomicInteger()

    /**
     * Gives a new unregistered type in each call, so that a rerun in one JVM logs the error again.
     */
    fun newUnregisteredType(): IElementType {
      return object : IElementType("STATEFUL_TOKEN_STORAGE_TEST_UNREGISTERED_" + counter.incrementAndGet(), Language.ANY, false) {}
    }
  }
}
