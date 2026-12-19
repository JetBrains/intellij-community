// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.tree.IElementType;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Expands {@link SegmentArray} contract by providing ability to attach additional data to target segment,
 * E.g., by holding mappings like {@code 'index <-> (data, (start; end))'}.
 * <p/>
 * The highlighter calls the {@code long} forms: {@link #setElementAt(int, int, int, long)}, {@link #getSegmentTokenData},
 * {@link #packTokenData}, {@link #unpackState(long)} and {@link #unpackToken(long)}.
 * Only an override of {@link #unpackTokenFromData(int)} still has an effect, through {@link #unpackToken(long)}.
 * An override of another deprecated {@code int} form has no effect on the highlighter.
 * <p/>
 * Not thread-safe.
 */
public class SegmentArrayWithData extends SegmentArray {
  private static final Logger LOG = Logger.getInstance(SegmentArrayWithData.class);

  /**
   * Logs one error for a class of storage that implements neither method of a codec pair of {@link DataStorage}.
   * The defaults of such a pair call each other, so the first call of the pair ends with {@link StackOverflowError}.
   * The value tells whether the class implements each pair.
   */
  private static final ClassValue<Boolean> IMPLEMENTS_CODEC = new ClassValue<Boolean>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      List<String> missingPairs = new ArrayList<>();
      addIfMissing(missingPairs, type, "setData", new Class<?>[]{int.class, int.class},
                   "setTokenData", new Class<?>[]{int.class, long.class});
      addIfMissing(missingPairs, type, "getData", new Class<?>[]{int.class}, "getTokenData", new Class<?>[]{int.class});
      addIfMissing(missingPairs, type, "packData", new Class<?>[]{IElementType.class, int.class, boolean.class},
                   "packTokenData", new Class<?>[]{IElementType.class, int.class, boolean.class});
      addIfMissing(missingPairs, type, "unpackStateFromData", new Class<?>[]{int.class}, "unpackState", new Class<?>[]{long.class});
      addIfMissing(missingPairs, type, "unpackTokenFromData", new Class<?>[]{int.class}, "unpackToken", new Class<?>[]{long.class});
      if (missingPairs.isEmpty()) {
        return true;
      }
      LOG.error(type.getName() + " implements neither method of the DataStorage pairs " +
                String.join(", ", missingPairs) + ". " +
                "The defaults of each pair call each other, so a call ends with StackOverflowError. Implement the long method of each pair.");
      return false;
    }
  };

  /**
   * Adds the pair of {@code intName} and {@code longName} to {@code missingPairs} when {@code type} implements neither method.
   */
  private static void addIfMissing(@NotNull List<String> missingPairs,
                                   @NotNull Class<?> type,
                                   @NotNull String intName,
                                   Class<?> @NotNull [] intParameters,
                                   @NotNull String longName,
                                   Class<?> @NotNull [] longParameters) {
    if (isDefaultOfDataStorage(type, intName, intParameters) && isDefaultOfDataStorage(type, longName, longParameters)) {
      missingPairs.add(intName + "/" + longName);
    }
  }

  private static boolean isDefaultOfDataStorage(@NotNull Class<?> type, @NotNull String name, Class<?> @NotNull ... parameterTypes) {
    try {
      return type.getMethod(name, parameterTypes).getDeclaringClass() == DataStorage.class;
    }
    catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Tells whether a class keeps the {@link #unpackTokenFromData} of {@code SegmentArrayWithData}, which asks the storage.
   */
  private static final ClassValue<Boolean> KEEPS_UNPACK_TOKEN_FROM_DATA = new ClassValue<Boolean>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      return isDeclaredHere(type, "unpackTokenFromData", int.class);
    }
  };

  /**
   * Tells whether a class keeps both {@link #unpackTokenFromData} and {@link #unpackToken} of {@code SegmentArrayWithData},
   * which ask the storage.
   */
  private static final ClassValue<Boolean> UNPACKS_WITH_STORAGE = new ClassValue<Boolean>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      return KEEPS_UNPACK_TOKEN_FROM_DATA.get(type) && isDeclaredHere(type, "unpackToken", long.class);
    }
  };

  private static boolean isDeclaredHere(@NotNull Class<?> type, @NotNull String name, @NotNull Class<?> parameterType) {
    try {
      return type.getMethod(name, parameterType).getDeclaringClass() == SegmentArrayWithData.class;
    }
    catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  private final boolean myKeepsUnpackTokenFromData = KEEPS_UNPACK_TOKEN_FROM_DATA.get(getClass());
  private final boolean myUnpacksWithStorage = UNPACKS_WITH_STORAGE.get(getClass());
  private DataStorage myStorage;

  public SegmentArrayWithData(@NotNull DataStorage storage) {
    IMPLEMENTS_CODEC.get(storage.getClass());
    myStorage = storage;
  }

  public @NotNull DataStorage createStorage() {
    return myStorage.createStorage();
  }

  public void setElementAt(int i, int startOffset, int endOffset, long data) {
    setElementAt(i, startOffset, endOffset);
    myStorage.setTokenData(i, data);
  }

  /**
   * @deprecated use {@link #setElementAt(int, int, int, long)} instead.
   */
  @Deprecated
  public void setElementAt(int i, int startOffset, int endOffset, int data) {
    setElementAt(i, startOffset, endOffset, myStorage.fromLegacyData(data));
  }


  @Override
  public void remove(int startIndex, int endIndex) {
    myStorage.remove(startIndex, endIndex, mySegmentCount);
    super.remove(startIndex, endIndex);
  }

  public void replace(int startIndex, int endIndex, @NotNull SegmentArrayWithData newData) {
    int oldLen = endIndex - startIndex;
    int newLen = newData.getSegmentCount();

    int delta = newLen - oldLen;
    if (delta < 0) {
      remove(endIndex + delta, endIndex);
    }
    else if (delta > 0) {
      SegmentArrayWithData deltaData = new SegmentArrayWithData(myStorage.createStorage());
      for (int i = oldLen; i < newLen; i++) {
        deltaData.setElementAt(i - oldLen, newData.getSegmentStart(i), newData.getSegmentEnd(i), newData.getSegmentTokenData(i));
      }
      insert(deltaData, startIndex + oldLen);
    }

    int common = Math.min(newLen, oldLen);
    replace(startIndex, newData, common);
  }


  protected void replace(int startOffset, @NotNull SegmentArrayWithData data, int len) {
    myStorage.replace(data.myStorage, startOffset, len);
    super.replace(startOffset, data, len);
  }

  public void insert(@NotNull SegmentArrayWithData segmentArray, int startIndex) {
    myStorage.insert(segmentArray.myStorage, startIndex, segmentArray.getSegmentCount(), mySegmentCount);
    super.insert(segmentArray, startIndex);
  }

  public long getSegmentTokenData(int index) {
    if (index < 0 || index >= mySegmentCount) {
      throw new IndexOutOfBoundsException("Wrong index: " + index);
    }
    return myStorage.getTokenData(index);
  }

  /**
   * Gives the legacy view of the datum, see {@link DataStorage#toLegacyData}.
   *
   * @deprecated use {@link #getSegmentTokenData} instead.
   */
  @Deprecated
  public int getSegmentData(int index) {
    return myStorage.toLegacyData(getSegmentTokenData(index));
  }

  static int @NotNull [] reallocateArray(int @NotNull [] array, int index) {
    if (index < array.length) return array;
    return ArrayUtil.realloc(array, calcCapacity(array.length, index));
  }

  public @NotNull SegmentArrayWithData copy() {
    final SegmentArrayWithData sa = new SegmentArrayWithData(createStorage());
    sa.mySegmentCount = mySegmentCount;
    sa.myStarts = myStarts.clone();
    sa.myEnds = myEnds.clone();
    sa.myStorage = myStorage.copy();
    return sa;
  }

  /**
   * Unpacks the lexer state from a datum of {@link #getSegmentTokenData(int)}.
   */
  public int unpackState(long data) {
    return myStorage.unpackState(data);
  }

  /**
   * Unpacks the token type from a datum of {@link #getSegmentTokenData(int)}.
   * A subclass that overrides {@link #unpackTokenFromData} gets the legacy view of the datum there.
   */
  public @NotNull IElementType unpackToken(long data) {
    if (!myKeepsUnpackTokenFromData) {
      return unpackTokenFromData(myStorage.toLegacyData(data));
    }
    return myStorage.unpackToken(data);
  }

  /**
   * Returns the index of the token type in {@code data}, see {@link DataStorage#unpackTokenIndex}.
   * Returns {@code -1} for a subclass that overrides {@link #unpackTokenFromData} or {@link #unpackToken}.
   */
  @ApiStatus.Internal
  public int unpackTokenIndex(long data) {
    if (!myUnpacksWithStorage) {
      return -1;
    }
    return myStorage.unpackTokenIndex(data);
  }

  /**
   * Packs the token type, the lexer state and the restartable flag into one datum.
   */
  public long packTokenData(@NotNull IElementType tokenType, int state, boolean restartable) {
    return myStorage.packTokenData(tokenType, state, restartable);
  }

  /**
   * Tells whether the lexer can restart at the segment of {@code data}, see {@link DataStorage#unpackRestartable}.
   */
  @ApiStatus.Internal
  public boolean unpackRestartable(long data) {
    return myStorage.unpackRestartable(data);
  }

  /**
   * Unpacks state from segment data returned by
   *
   * @param data see {@link SegmentArrayWithData#getSegmentData(int)}
   * @return lexer state stored in data
   * @deprecated use {@link #unpackState(long)} instead.
   */
  @Deprecated
  public int unpackStateFromData(int data) {
    return myStorage.unpackStateFromData(data);
  }

  /**
   * Unpacks token type from segment data returned by
   * {@link SegmentArrayWithData#getSegmentData(int)}
   *
   * @param data to unpack
   * @return element type stored in data
   * @throws IndexOutOfBoundsException if encoded IElementType can not be found in IElementType registry
   * @deprecated use {@link #unpackToken(long)} instead.
   */
  @Deprecated
  public @NotNull IElementType unpackTokenFromData(int data) {
    return myStorage.unpackTokenFromData(data);
  }

  /**
   * Packs tokenType and lexer state in data
   *
   * @param tokenType          lexer current token type
   * @param state              lexer current state
   * @param isRestartableState true if state is restartable
   * @return packed lexer state and tokenType in data
   * @deprecated use {@link #packTokenData} instead.
   */
  @Deprecated
  public int packData(@NotNull IElementType tokenType, int state, boolean isRestartableState) {
    return myStorage.packData(tokenType, state, isRestartableState);
  }
}
