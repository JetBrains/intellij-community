// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.psi.tree.IElementType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * A storage for storing data in {@link SegmentArrayWithData}.
 * Encapsulates segment data logic processing.
 * <p>
 * The interface has two sets of codec methods. The {@code long} set is {@link #packTokenData}, {@link #setTokenData},
 * {@link #getTokenData}, {@link #unpackState}, {@link #unpackToken}, {@link #toLegacyData} and {@link #fromLegacyData}.
 * The deprecated {@code int} set is {@link #packData}, {@link #setData}, {@link #getData}, {@link #unpackStateFromData}
 * and {@link #unpackTokenFromData}.
 * <p>
 * A class implements one full set. The defaults of each set call the other set through the legacy view.
 * A class that implements neither method of a pair (for example, neither {@code setData} nor {@code setTokenData})
 * recurses until {@link StackOverflowError}. {@link SegmentArrayWithData} logs one error for such a class.
 * <p>
 * The legacy view is the {@code int} form of a {@code long} datum. The default {@link #toLegacyData} returns the datum
 * when it fits an {@code int}. Otherwise it returns the low 16 bits of the state in bits 31..16 and the low 16 bits of the
 * token index in bits 15..0.
 * The default {@link #fromLegacyData} widens the {@code int}.
 * The two defaults are not inverse for every datum. So a class that implements the {@code long} set overrides both
 * {@link #toLegacyData} and {@link #fromLegacyData}, and each one undoes the other.
 */
public interface DataStorage {
  /**
   * @deprecated implement and call {@link #setTokenData} instead.
   */
  @Deprecated
  default void setData(int segmentIndex, int data) {
    setTokenData(segmentIndex, fromLegacyData(data));
  }

  void remove(int startIndex, int endIndex, int mySegmentCount);

  void replace(@NotNull DataStorage storage, int startOffset, int len);

  void insert(@NotNull DataStorage storageToInsert, int startIndex, int segmentCountToInsert, int segmentCount);

  /**
   * @deprecated implement and call {@link #getTokenData} instead.
   */
  @Deprecated
  default int getData(int index) {
    return toLegacyData(getTokenData(index));
  }

  /**
   * @deprecated implement and call {@link #packTokenData} instead.
   */
  @Deprecated
  default int packData(@NotNull IElementType tokenType, int state, boolean isRestartableState) {
    return toLegacyData(packTokenData(tokenType, state, isRestartableState));
  }

  /**
   * @deprecated implement and call {@link #unpackState} instead.
   */
  @Deprecated
  default int unpackStateFromData(int data) {
    return unpackState(fromLegacyData(data));
  }

  /**
   * @deprecated implement and call {@link #unpackToken} instead.
   */
  @Deprecated
  default @NotNull IElementType unpackTokenFromData(int data) {
    return unpackToken(fromLegacyData(data));
  }

  /**
   * Packs the token type, the lexer state and the restartable flag into one datum.
   */
  default long packTokenData(@NotNull IElementType tokenType, int state, boolean restartable) {
    return fromLegacyData(packData(tokenType, state, restartable));
  }

  default void setTokenData(int segmentIndex, long data) {
    setData(segmentIndex, toLegacyData(data));
  }

  default long getTokenData(int segmentIndex) {
    return fromLegacyData(getData(segmentIndex));
  }

  default int unpackState(long data) {
    return unpackStateFromData(toLegacyData(data));
  }

  default @NotNull IElementType unpackToken(long data) {
    return unpackTokenFromData(toLegacyData(data));
  }

  /**
   * Returns the {@link IElementType#getRegistryIndex() index} of the token type that {@link #unpackToken} gives for {@code data},
   * or {@code -1} when this storage does not know it.
   * The method does not delegate to the {@code int} set. The default gives {@code -1}.
   */
  @ApiStatus.Internal
  default int unpackTokenIndex(long data) {
    return -1;
  }

  /**
   * Tells whether the lexer can restart at the segment of {@code data}.
   * Every platform storage keeps a non-negative datum for a restartable segment.
   */
  default boolean unpackRestartable(long data) {
    return data >= 0;
  }

  /**
   * Gives the {@code int} form of {@code data} for the deprecated {@code int} set.
   */
  default int toLegacyData(long data) {
    int legacy = (int)data;
    if (legacy == data) {
      return legacy;
    }
    return ((unpackState(data) & 0xFFFF) << 16) | (unpackTokenIndex(data) & 0xFFFF);
  }

  /**
   * Gives the {@code long} datum of an {@code int} datum of the deprecated {@code int} set.
   */
  default long fromLegacyData(int data) {
    return data;
  }

  @NotNull
  DataStorage copy();

  @NotNull
  DataStorage createStorage();
}
