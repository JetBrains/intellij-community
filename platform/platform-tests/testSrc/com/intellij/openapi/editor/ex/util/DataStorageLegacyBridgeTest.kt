// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lang.Language
import com.intellij.psi.tree.IElementType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks the defaults of [DataStorage] that bridge the deprecated `int` set and the `long` set.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal class DataStorageLegacyBridgeTest {
  @Test
  fun `the long set of an int storage calls its int set`() {
    val storage = IntSetStorage()
    storage.setTokenData(0, 0x0007_0005L)
    assertThat(storage.getData(0)).isEqualTo(0x0007_0005)
    assertThat(storage.getTokenData(0)).isEqualTo(0x0007_0005L)
    for (restartable in listOf(true, false)) {
      val data = storage.packTokenData(TOKEN_TYPE, 7, restartable)
      assertThat(storage.unpackState(data)).isEqualTo(7)
      assertThat(storage.unpackToken(data)).isSameAs(TOKEN_TYPE)
      assertThat(storage.unpackRestartable(data)).isEqualTo(restartable)
    }
  }

  @Test
  fun `the int set of a long storage calls its long set`() {
    val storage = LongSetStorage()
    val legacy = storage.packData(TOKEN_TYPE, 7, true)
    storage.setData(0, legacy)
    assertThat(storage.getTokenData(0)).isEqualTo(storage.packTokenData(TOKEN_TYPE, 7, true))
    assertThat(storage.getData(0)).isEqualTo(legacy)
    for (restartable in listOf(true, false)) {
      val data = storage.packData(TOKEN_TYPE, 7, restartable)
      assertThat(storage.unpackStateFromData(data)).isEqualTo(7)
      assertThat(storage.unpackTokenFromData(data)).isSameAs(TOKEN_TYPE)
    }
  }

  @Test
  fun `the legacy view of an int storage keeps each int`() {
    val storage = IntSetStorage()
    for (data in listOf(0, 1, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
      assertThat(storage.toLegacyData(storage.fromLegacyData(data))).isEqualTo(data)
    }
  }

  @Test
  fun `a segment array gives the long datum and its legacy view`() {
    val segments = SegmentArrayWithData(IntSetStorage())
    segments.setElementAt(0, 0, 1, 7L)
    assertThat(segments.getSegmentTokenData(0)).isEqualTo(7L)
    assertThat(segments.getSegmentData(0)).isEqualTo(7)
  }

  @Test
  fun `a segment array that unpacks token types itself wins in the long set`() {
    val segments = object : SegmentArrayWithData(IntSetStorage()) {
      override fun unpackTokenFromData(data: Int): IElementType = OTHER_TOKEN_TYPE
    }
    val data = segments.packTokenData(TOKEN_TYPE, 0, true)
    assertThat(segments.unpackToken(data)).isSameAs(OTHER_TOKEN_TYPE)
    assertThat(segments.unpackTokenIndex(data)).isEqualTo(-1)
  }

  private companion object {
    val TOKEN_TYPE = IElementType("DATA_STORAGE_LEGACY_BRIDGE_TEST", Language.ANY)
    val OTHER_TOKEN_TYPE = IElementType("DATA_STORAGE_LEGACY_BRIDGE_TEST_OTHER", Language.ANY)
  }
}

/**
 * Implements only the deprecated `int` set, as an old plugin storage does: the state in bits 30..16, the index in bits 15..0,
 * and bit 31 for a segment that is not restartable.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class IntSetStorage(data: IntArray = IntArray(INITIAL_SIZE)) : IntArrayDataStorage(data) {
  override fun packData(tokenType: IElementType, state: Int, isRestartableState: Boolean): Int {
    val data = (state shl 16) or (tokenType.registryIndex and 0xFFFF)
    return if (isRestartableState) data else data or Int.MIN_VALUE
  }

  override fun unpackStateFromData(data: Int): Int = (data and Int.MAX_VALUE) ushr 16

  override fun unpackTokenFromData(data: Int): IElementType = IElementType.find(data and 0xFFFF)

  override fun copy(): DataStorage = IntSetStorage(myData)

  override fun createStorage(): DataStorage = IntSetStorage()
}

/**
 * Implements only the `long` set: the index in bits 62..32, the state in bits 31..0, and bit 63 for a segment that is not
 * restartable. The legacy view keeps 16 bits of the state and 16 bits of the index.
 */
private class LongSetStorage : DataStorage {
  private var data = LongArray(INITIAL_SIZE)

  override fun packTokenData(tokenType: IElementType, state: Int, restartable: Boolean): Long {
    return pack(tokenType.registryIndex, state, restartable)
  }

  override fun setTokenData(segmentIndex: Int, data: Long) {
    if (segmentIndex >= this.data.size) {
      this.data = this.data.copyOf(segmentIndex + 1)
    }
    this.data[segmentIndex] = data
  }

  override fun getTokenData(segmentIndex: Int): Long = data[segmentIndex]

  override fun unpackState(data: Long): Int = data.toInt()

  override fun unpackToken(data: Long): IElementType = IElementType.find(unpackTokenIndex(data))

  override fun unpackTokenIndex(data: Long): Int = (data ushr 32).toInt() and Int.MAX_VALUE

  override fun toLegacyData(data: Long): Int = ((unpackState(data) and 0xFFFF) shl 16) or (unpackTokenIndex(data) and 0xFFFF)

  override fun fromLegacyData(data: Int): Long = pack(data and 0xFFFF, data shr 16, true)

  override fun remove(startIndex: Int, endIndex: Int, mySegmentCount: Int) {
    throw UnsupportedOperationException()
  }

  override fun replace(storage: DataStorage, startOffset: Int, len: Int) {
    throw UnsupportedOperationException()
  }

  override fun insert(storageToInsert: DataStorage, startIndex: Int, segmentCountToInsert: Int, segmentCount: Int) {
    throw UnsupportedOperationException()
  }

  override fun copy(): DataStorage = throw UnsupportedOperationException()

  override fun createStorage(): DataStorage = LongSetStorage()

  private fun pack(tokenIndex: Int, state: Int, restartable: Boolean): Long {
    val data = (tokenIndex.toLong() shl 32) or (state.toLong() and 0xFFFF_FFFFL)
    return if (restartable) data else data or Long.MIN_VALUE
  }
}

private const val INITIAL_SIZE = 16
