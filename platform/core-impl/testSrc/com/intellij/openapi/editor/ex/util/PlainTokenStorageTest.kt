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
 * Checks [PlainTokenStorage].
 */
@TestApplication
internal class PlainTokenStorageTest {
  private val storage = PlainTokenStorage()

  @Test
  fun `a datum keeps the index and the flag`() {
    for (index in INDICES) {
      for (state in STATES) {
        for (restartable in listOf(true, false)) {
          val data = PlainTokenStorage.pack(index, state, restartable)
          assertThat(storage.unpackTokenIndex(data)).describedAs("index of %d", index).isEqualTo(index)
          assertThat(storage.unpackState(data)).isEqualTo(0)
          assertThat(storage.unpackRestartable(data)).describedAs("flag of %d", index).isEqualTo(restartable)
        }
      }
    }
  }

  @Test
  fun `a datum fits an int and the legacy view is the form of ShortBasedStorage`() {
    for (index in INDICES) {
      for (restartable in listOf(true, false)) {
        val data = PlainTokenStorage.pack(index, 0, restartable)
        assertThat(data.toInt().toLong()).isEqualTo(data)
        val legacy = storage.toLegacyData(data)
        assertThat(legacy).describedAs("legacy view of %d", index).isEqualTo(if (restartable) index else -index)
        val expected = if (index == 0) PlainTokenStorage.pack(0, 0, true) else data
        assertThat(storage.fromLegacyData(legacy)).describedAs("datum of %d", index).isEqualTo(expected)
      }
    }
  }

  @Test
  fun `a decoder of ShortBasedStorage gets the token type from the legacy view`() {
    for (restartable in listOf(true, false)) {
      val legacy = storage.toLegacyData(storage.packTokenData(TOKEN_TYPE, 0, restartable))
      @Suppress("DEPRECATION")
      assertThat(ShortBasedStorage().unpackTokenFromData(legacy)).describedAs("restartable %s", restartable).isSameAs(TOKEN_TYPE)
    }
  }

  @Test
  fun `the legacy view of a type without an index gives no index back`() {
    for (restartable in listOf(true, false)) {
      val data = PlainTokenStorage.pack(-1, 0, restartable)
      assertThat(storage.fromLegacyData(storage.toLegacyData(data))).isEqualTo(data)
    }
  }

  @Test
  fun `a negative index gives no index`() {
    for (restartable in listOf(true, false)) {
      val data = PlainTokenStorage.pack(-1, 0, restartable)
      assertThat(storage.unpackTokenIndex(data)).isEqualTo(-1)
      assertThat(storage.unpackToken(data)).isSameAs(TokenType.BAD_CHARACTER)
      assertThat(storage.unpackRestartable(data)).isEqualTo(restartable)
    }
  }

  @Test
  fun `a registered token type comes back`() {
    for (restartable in listOf(true, false)) {
      val data = storage.packTokenData(TOKEN_TYPE, 7, restartable)
      assertThat(storage.unpackToken(data)).isSameAs(TOKEN_TYPE)
      assertThat(storage.unpackTokenIndex(data)).isEqualTo(TOKEN_TYPE.registryIndex)
      assertThat(storage.unpackRestartable(data)).isEqualTo(restartable)
    }
  }

  @Test
  fun `a type above 32 767 comes back`() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val tokenType = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      for (restartable in listOf(true, false)) {
        val data = storage.packTokenData(tokenType, 0, restartable)
        assertThat(storage.unpackToken(data)).isSameAs(tokenType)
        assertThat(storage.unpackTokenIndex(data)).isEqualTo(40_000)
      }
    }
  }

  @Test
  fun `an unregistered token type logs one error and gives the bad character`() {
    val unregistered = newUnregisteredType()
    var data = 0L
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      data = storage.packTokenData(unregistered, 0, true)
      storage.packTokenData(unregistered, 0, false)
    }
    assertThat(error).hasMessageContaining("is not registered")
    assertThat(storage.unpackToken(data)).isSameAs(TokenType.BAD_CHARACTER)
    assertThat(storage.unpackTokenIndex(data)).isEqualTo(-1)
    assertThat(storage.unpackRestartable(data)).isTrue()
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
      PlainTokenStorage.pack(70_000, 0, true),
      PlainTokenStorage.pack(5, 0, false),
      PlainTokenStorage.pack(65_536, 0, true),
      PlainTokenStorage.pack(-1, 0, false),
    ))
  }

  @Test
  fun `the storage widens at the first datum that does not fit`() {
    val narrow = listOf(PlainTokenStorage.pack(5, 0, true), PlainTokenStorage.pack(32_767, 0, false),
                        PlainTokenStorage.pack(0, 0, false))
    for (wide in listOf(PlainTokenStorage.pack(32_768, 0, true), PlainTokenStorage.pack(32_768, 0, false),
                        PlainTokenStorage.pack(-1, 0, true))) {
      assertNarrowDataWidenOnce(PlainTokenStorage(), narrow, wide) { (it as PlainTokenStorage).isCompact }
    }
  }

  private companion object {
    val INDICES = listOf(0, 1, 32_767, 32_768, 65_535, 65_536, 2_147_483_646)
    val STATES = listOf(0, -1, 65_535, 65_536, Int.MIN_VALUE, Int.MAX_VALUE)
    val TOKEN_TYPE = IElementType("PLAIN_TOKEN_STORAGE_TEST", Language.ANY)
    val counter = AtomicInteger()

    /**
     * Gives a new unregistered type in each call, so that a rerun in one JVM logs the error again.
     */
    fun newUnregisteredType(): IElementType {
      return object : IElementType("PLAIN_TOKEN_STORAGE_TEST_UNREGISTERED_" + counter.incrementAndGet(), Language.ANY, false) {}
    }
  }
}
