// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lang.Language
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks [DataStorage.unpackTokenIndex] and [DataStorage.unpackRestartable].
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
@TestApplication
internal class DataStorageTokenIndexTest {
  @Test
  fun `the short storage gives the index of the token type in the data`() {
    assertIndexOfTokenType(ShortBasedStorage())
  }

  @Test
  fun `the int storage gives the index of the token type in the data`() {
    assertIndexOfTokenType(IntBasedStorage())
  }

  @Test
  fun `the plain tier gives the index of the token type in the data`() {
    assertIndexOfTokenTypeInTier(PlainTokenStorage())
  }

  @Test
  fun `the stateful tier gives the index of the token type in the data`() {
    assertIndexOfTokenTypeInTier(StatefulTokenStorage())
  }

  @Test
  fun `a subclass of a storage does not know the index`() {
    for (storage in listOf(object : ShortBasedStorage() {}, object : IntBasedStorage() {})) {
      val data = storage.packData(TOKEN_TYPE, 0, true)
      assertThat(storage.unpackTokenIndex(data.toLong())).isEqualTo(-1)
      val tokenData = storage.packTokenData(TOKEN_TYPE, 0, true)
      assertThat(storage.unpackTokenIndex(tokenData)).isEqualTo(-1)
    }
  }

  @Test
  fun `a segment array that keeps the unpacking of its storage gives the index`() {
    val segments = object : SegmentArrayWithData(ShortBasedStorage()) {}
    val data = segments.packData(TOKEN_TYPE, 0, true)
    assertThat(segments.unpackTokenIndex(data.toLong())).isEqualTo(TOKEN_TYPE.registryIndex)
    segments.setElementAt(0, 0, 1, segments.packTokenData(TOKEN_TYPE, 0, true))
    assertThat(segments.unpackTokenIndex(segments.getSegmentTokenData(0))).isEqualTo(TOKEN_TYPE.registryIndex)
  }

  @Test
  fun `a segment array that unpacks token types itself does not know the index`() {
    val segments = object : SegmentArrayWithData(ShortBasedStorage()) {
      override fun unpackTokenFromData(data: Int): IElementType {
        return OTHER_TOKEN_TYPE
      }
    }
    val data = segments.packData(TOKEN_TYPE, 0, true)
    assertThat(segments.unpackTokenIndex(data.toLong())).isEqualTo(-1)
    segments.setElementAt(0, 0, 1, segments.packTokenData(TOKEN_TYPE, 0, true))
    assertThat(segments.unpackTokenIndex(segments.getSegmentTokenData(0))).isEqualTo(-1)
  }

  @Test
  fun `the short storage reads the restartable flag from the sign of the datum`() {
    val storage = ShortBasedStorage()
    assertThat(storage.unpackRestartable(storage.packData(TOKEN_TYPE, 0, false).toLong())).isFalse()
    assertThat(storage.unpackRestartable(storage.packData(TOKEN_TYPE, 0, true).toLong())).isTrue()
  }

  @Test
  fun `the short storage logs no error for a type above 32 767`() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val tokenType = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      val errors = mutableListOf<String>()
      val processor = object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
          errors.add(t?.message ?: message)
          return Action.NONE
        }
      }
      LoggedErrorProcessor.executeWith(processor).use {
        ShortBasedStorage().packData(tokenType, 0, true)
      }
      assertThat(errors).isEmpty()
    }
  }

  private fun assertIndexOfTokenType(storage: DataStorage) {
    for (restartable in listOf(true, false)) {
      val data = storage.packData(TOKEN_TYPE, 0, restartable)
      assertThat(storage.unpackTokenIndex(data.toLong())).isEqualTo(TOKEN_TYPE.registryIndex)
      assertThat(storage.unpackTokenFromData(data)).isSameAs(TOKEN_TYPE)
      val tokenData = storage.packTokenData(TOKEN_TYPE, 0, restartable)
      assertThat(storage.unpackTokenIndex(tokenData)).isEqualTo(TOKEN_TYPE.registryIndex)
      assertThat(storage.unpackToken(tokenData)).isSameAs(TOKEN_TYPE)
    }
  }

  private fun assertIndexOfTokenTypeInTier(storage: DataStorage) {
    for (restartable in listOf(true, false)) {
      val tokenData = storage.packTokenData(TOKEN_TYPE, 0, restartable)
      assertThat(storage.unpackTokenIndex(tokenData)).isEqualTo(TOKEN_TYPE.registryIndex)
      assertThat(storage.unpackToken(tokenData)).isSameAs(TOKEN_TYPE)
      assertThat(storage.unpackTokenFromData(storage.packData(TOKEN_TYPE, 0, restartable))).isSameAs(TOKEN_TYPE)
    }
  }

  private companion object {
    val TOKEN_TYPE = IElementType("DATA_STORAGE_TOKEN_INDEX_TEST", Language.ANY)
    val OTHER_TOKEN_TYPE = IElementType("DATA_STORAGE_TOKEN_INDEX_TEST_OTHER", Language.ANY)
  }
}
