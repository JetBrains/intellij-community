// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.util.ArrayUtil
import org.jetbrains.annotations.ApiStatus

/**
 * The storage of [SegmentArrayWithData] for a lexer that restarts only at its initial state.
 * `LexerEditorHighlighter` uses it for each lexer that is not a [com.intellij.lexer.RestartableLexer].
 *
 * The datum of a segment is an `int`: the [index][IElementType.getRegistryIndex] `idx` of the token type
 * for a restartable segment, and `~idx` for a non-restartable segment.
 * So a datum that is not negative is restartable.
 * The storage does not keep the lexer state, and [unpackState] gives `0`.
 *
 * The storage keeps each datum in a `short[]` while each datum fits a `short`, that is, while each index is below 32 768.
 * The first datum that does not fit moves all data to an `int[]`, and the storage keeps the `int[]` after that.
 * Most files use only token types below 32 768, so the storage needs 2 bytes per segment.
 *
 * A token type without an index gets the id [Int.MAX_VALUE], and the storage logs one error for the type.
 * [unpackTokenIndex] gives `-1` for this id, and [unpackToken] gives [TokenType.BAD_CHARACTER].
 *
 * The legacy view is the form of the deprecated `ShortBasedStorage`: `idx` for a restartable segment and `-idx`
 * for a non-restartable segment. So an old decoder with [Math.abs] still gets the index.
 * The legacy view of the index 0 has no flag, so [fromLegacyData] gives a restartable datum for it.
 * The deprecated pair `getSegmentData` and `unpackTokenFromData` of [SegmentArrayWithData] still round-trips.
 */
@ApiStatus.Internal
class PlainTokenStorage private constructor(
  /**
   * The data while each datum fits a `short`, or `null` after the move to [ints].
   */
  private var shorts: ShortArray?,
  /**
   * The data after the first datum that does not fit a `short`, or `null` before it.
   */
  private var ints: IntArray?,
) : DataStorage {
  constructor() : this(ShortArray(SegmentArray.INITIAL_SIZE), null)

  /**
   * Tells whether the storage keeps its data in a `short[]`.
   */
  internal val isCompact: Boolean
    get() = shorts != null

  override fun packTokenData(tokenType: IElementType, state: Int, restartable: Boolean): Long {
    val index = tokenType.registryIndex
    if (index < 0) {
      UnregisteredTokenTypes.reportOnce(tokenType)
    }
    return pack(index, state, restartable)
  }

  override fun setTokenData(segmentIndex: Int, data: Long) {
    var shorts = shorts
    if (shorts != null) {
      val value = data.toShort()
      if (value.toLong() == data) {
        if (segmentIndex >= shorts.size) {
          shorts = ArrayUtil.realloc(shorts, SegmentArray.calcCapacity(shorts.size, segmentIndex))
          this.shorts = shorts
        }
        shorts[segmentIndex] = value
        return
      }
      widen()
    }
    val ints = SegmentArrayWithData.reallocateArray(ints!!, segmentIndex + 1)
    this.ints = ints
    ints[segmentIndex] = data.toInt()
  }

  override fun getTokenData(segmentIndex: Int): Long {
    val shorts = shorts
    return if (shorts != null) shorts[segmentIndex].toLong() else ints!![segmentIndex].toLong()
  }

  /**
   * Moves the data from [shorts] to [ints].
   */
  private fun widen() {
    val shorts = shorts!!
    ints = IntArray(shorts.size) { shorts[it].toInt() }
    this.shorts = null
  }

  override fun unpackState(data: Long): Int = 0

  override fun unpackToken(data: Long): IElementType {
    val index = unpackTokenIndex(data)
    return if (index < 0) TokenType.BAD_CHARACTER else IElementType.find(index)
  }

  override fun unpackTokenIndex(data: Long): Int {
    val id = if (data >= 0) data.toInt() else data.toInt().inv()
    return if (id == NO_INDEX) -1 else id
  }

  override fun toLegacyData(data: Long): Int {
    val datum = data.toInt()
    return if (datum >= 0) datum else -datum.inv()
  }

  override fun fromLegacyData(data: Int): Long {
    return (if (data >= 0) data else (-data).inv()).toLong()
  }

  override fun remove(startIndex: Int, endIndex: Int, segmentCount: Int) {
    if (endIndex < segmentCount) {
      val shorts = shorts
      if (shorts != null) {
        System.arraycopy(shorts, endIndex, shorts, startIndex, segmentCount - endIndex)
      }
      else {
        val ints = ints!!
        System.arraycopy(ints, endIndex, ints, startIndex, segmentCount - endIndex)
      }
    }
  }

  override fun replace(storage: DataStorage, startOffset: Int, len: Int) {
    val source = storage as PlainTokenStorage
    if (shorts != null && source.shorts == null) {
      widen()
    }
    val shorts = shorts
    if (shorts != null) {
      System.arraycopy(source.shorts!!, 0, shorts, startOffset, len)
    }
    else {
      System.arraycopy(source.intsOf(len), 0, ints!!, startOffset, len)
    }
  }

  override fun insert(storageToInsert: DataStorage, startIndex: Int, segmentCountToInsert: Int, segmentCount: Int) {
    val source = storageToInsert as PlainTokenStorage
    if (shorts != null && source.shorts == null) {
      widen()
    }
    val shorts = shorts
    if (shorts != null) {
      this.shorts = insert(shorts, source.shorts!!, startIndex, segmentCountToInsert, segmentCount)
    }
    else {
      ints = SegmentArray.insert(ints!!, source.intsOf(segmentCountToInsert), startIndex, segmentCountToInsert, segmentCount)
    }
  }

  /**
   * Gives the first [len] data as an `int[]`. It does not copy [ints].
   */
  private fun intsOf(len: Int): IntArray {
    ints?.let { return it }
    val shorts = shorts!!
    return IntArray(len) { shorts[it].toInt() }
  }

  override fun copy(): DataStorage = PlainTokenStorage(shorts?.clone(), ints?.clone())

  override fun createStorage(): DataStorage = PlainTokenStorage()

  internal companion object {
    private const val NO_INDEX = Int.MAX_VALUE

    /**
     * Packs the index of a token type and the restartable flag. The storage does not keep [state].
     * A negative [tokenIndex] gives the id of a token type without an index.
     * A test calls it with an index that no registered type has.
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun pack(tokenIndex: Int, state: Int, restartable: Boolean): Long {
      val id = if (tokenIndex < 0) NO_INDEX else tokenIndex
      return if (restartable) id.toLong() else id.inv().toLong()
    }

    private fun insert(array: ShortArray, insertArray: ShortArray, startIndex: Int, insertLength: Int, segmentCount: Int): ShortArray {
      var newArray = array
      if (segmentCount + insertLength >= array.size) {
        newArray = ArrayUtil.realloc(array, SegmentArray.calcCapacity(array.size, segmentCount + insertLength))
      }
      if (startIndex < segmentCount) {
        System.arraycopy(newArray, startIndex, newArray, startIndex + insertLength, segmentCount - startIndex)
      }
      System.arraycopy(insertArray, 0, newArray, startIndex, insertLength)
      return newArray
    }
  }
}
