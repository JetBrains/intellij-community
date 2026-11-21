// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.util.ArrayUtil
import org.jetbrains.annotations.ApiStatus

/**
 * The storage of [SegmentArrayWithData] for a [com.intellij.lexer.RestartableLexer].
 * `LexerEditorHighlighter` uses it for each such lexer.
 *
 * The storage keeps one `long` per segment. Bit 63 is set for a non-restartable segment, so a datum that is not negative
 * is restartable. Bits 62..32 hold the [index][IElementType.getRegistryIndex] of the token type, and bits 31..0 hold
 * the full lexer state.
 *
 * The storage keeps each datum in a compact `int` while the index is below 32 768 and the state fits a `short`.
 * The compact datum keeps the flag in bit 31, the index in bits 30..16 and the state in bits 15..0.
 * The first datum that does not fit moves all data to a `long[]`, and the storage keeps the `long[]` after that.
 * Most files use only token types below 32 768 and small lexer states, so the storage needs 4 bytes per segment.
 *
 * A token type without an index gets the id `0x7FFFFFFF`, and the storage logs one error for the type.
 * [unpackTokenIndex] gives `-1` for this id, and [unpackToken] gives [TokenType.BAD_CHARACTER].
 *
 * The legacy view of a datum always has the low 16 bits of the state in bits 31..16 and the low 16 bits of the index in bits 15..0.
 * A token type without an index has the legacy index `0xFFFF`. The legacy view has no restartable flag,
 * so [fromLegacyData] gives a restartable datum.
 * So the legacy view gives back the token type only up to the index 65 534.
 */
@ApiStatus.Internal
class StatefulTokenStorage private constructor(
  /**
   * The compact data while each datum fits, or `null` after the move to [longs].
   */
  private var ints: IntArray?,
  /**
   * The data after the first datum that does not fit a compact `int`, or `null` before it.
   */
  private var longs: LongArray?,
) : DataStorage {
  constructor() : this(IntArray(SegmentArray.INITIAL_SIZE), null)

  /**
   * Tells whether the storage keeps its data in compact `int`s.
   */
  internal val isCompact: Boolean
    get() = ints != null

  override fun packTokenData(tokenType: IElementType, state: Int, restartable: Boolean): Long {
    val index = tokenType.registryIndex
    if (index < 0) {
      UnregisteredTokenTypes.reportOnce(tokenType)
    }
    return pack(index, state, restartable)
  }

  override fun setTokenData(segmentIndex: Int, data: Long) {
    var ints = ints
    if (ints != null) {
      if (fitsCompact(data)) {
        if (segmentIndex >= ints.size) {
          ints = ArrayUtil.realloc(ints, SegmentArray.calcCapacity(ints.size, segmentIndex))
          this.ints = ints
        }
        ints[segmentIndex] = compact(data)
        return
      }
      widen()
    }
    val longs = reallocateArray(longs!!, segmentIndex)
    this.longs = longs
    longs[segmentIndex] = data
  }

  override fun getTokenData(segmentIndex: Int): Long {
    val ints = ints
    return if (ints != null) expand(ints[segmentIndex]) else longs!![segmentIndex]
  }

  /**
   * Moves the data from [ints] to [longs].
   */
  private fun widen() {
    val ints = ints!!
    longs = LongArray(ints.size) { expand(ints[it]) }
    this.ints = null
  }

  override fun unpackState(data: Long): Int = data.toInt()

  override fun unpackToken(data: Long): IElementType {
    val index = unpackTokenIndex(data)
    return if (index < 0) TokenType.BAD_CHARACTER else IElementType.find(index)
  }

  override fun unpackTokenIndex(data: Long): Int {
    val id = (data ushr 32).toInt() and NO_INDEX
    return if (id == NO_INDEX) -1 else id
  }

  override fun toLegacyData(data: Long): Int {
    return ((unpackState(data) and 0xFFFF) shl 16) or (unpackTokenIndex(data) and 0xFFFF)
  }

  override fun fromLegacyData(data: Int): Long {
    val index = data and 0xFFFF
    return pack(if (index == 0xFFFF) -1 else index, data shr 16, true)
  }

  override fun remove(startIndex: Int, endIndex: Int, segmentCount: Int) {
    if (endIndex < segmentCount) {
      val ints = ints
      if (ints != null) {
        System.arraycopy(ints, endIndex, ints, startIndex, segmentCount - endIndex)
      }
      else {
        val longs = longs!!
        System.arraycopy(longs, endIndex, longs, startIndex, segmentCount - endIndex)
      }
    }
  }

  override fun replace(storage: DataStorage, startOffset: Int, len: Int) {
    val source = storage as StatefulTokenStorage
    if (ints != null && source.ints == null) {
      widen()
    }
    val ints = ints
    if (ints != null) {
      System.arraycopy(source.ints!!, 0, ints, startOffset, len)
    }
    else {
      System.arraycopy(source.longsOf(len), 0, longs!!, startOffset, len)
    }
  }

  override fun insert(storageToInsert: DataStorage, startIndex: Int, segmentCountToInsert: Int, segmentCount: Int) {
    val source = storageToInsert as StatefulTokenStorage
    if (ints != null && source.ints == null) {
      widen()
    }
    val ints = ints
    if (ints != null) {
      this.ints = SegmentArray.insert(ints, source.ints!!, startIndex, segmentCountToInsert, segmentCount)
    }
    else {
      longs = insert(longs!!, source.longsOf(segmentCountToInsert), startIndex, segmentCountToInsert, segmentCount)
    }
  }

  /**
   * Gives the first [len] data as a `long[]`. It does not copy [longs].
   */
  private fun longsOf(len: Int): LongArray {
    longs?.let { return it }
    val ints = ints!!
    return LongArray(len) { expand(ints[it]) }
  }

  override fun copy(): DataStorage = StatefulTokenStorage(ints?.clone(), longs?.clone())

  override fun createStorage(): DataStorage = StatefulTokenStorage()

  internal companion object {
    private const val NO_INDEX = 0x7FFFFFFF

    /**
     * Packs the index of a token type, the lexer state and the restartable flag.
     * A negative [tokenIndex] gives the id of a token type without an index.
     * A test calls it with an index that no registered type has.
     */
    internal fun pack(tokenIndex: Int, state: Int, restartable: Boolean): Long {
      val id = if (tokenIndex < 0) NO_INDEX.toLong() else tokenIndex.toLong()
      val data = (id shl 32) or (state.toLong() and 0xFFFFFFFFL)
      return if (restartable) data else data or Long.MIN_VALUE
    }

    /**
     * Tells whether [data] has an index below 32 768 and a state that fits a `short`.
     */
    internal fun fitsCompact(data: Long): Boolean {
      val index = (data ushr 32).toInt() and NO_INDEX
      val state = data.toInt()
      return index < 0x8000 && state.toShort().toInt() == state
    }

    /**
     * Gives the compact `int` of [data], which [fitsCompact] accepts.
     */
    internal fun compact(data: Long): Int {
      val high = (data ushr 32).toInt()
      return (high and Int.MIN_VALUE) or (high shl 16) or (data.toInt() and 0xFFFF)
    }

    /**
     * Gives the datum of a compact `int`.
     */
    internal fun expand(compact: Int): Long {
      val high = (compact.toLong() and 0x80000000L) or ((compact ushr 16) and 0x7FFF).toLong()
      return (high shl 32) or (compact.toShort().toLong() and 0xFFFFFFFFL)
    }

    private fun insert(array: LongArray, insertArray: LongArray, startIndex: Int, insertLength: Int, segmentCount: Int): LongArray {
      val newArray = reallocateArray(array, segmentCount + insertLength)
      if (startIndex < segmentCount) {
        System.arraycopy(newArray, startIndex, newArray, startIndex + insertLength, segmentCount - startIndex)
      }
      System.arraycopy(insertArray, 0, newArray, startIndex, insertLength)
      return newArray
    }

    private fun reallocateArray(array: LongArray, index: Int): LongArray {
      if (index < array.size) return array
      return ArrayUtil.realloc(array, SegmentArray.calcCapacity(array.size, index))
    }
  }
}
