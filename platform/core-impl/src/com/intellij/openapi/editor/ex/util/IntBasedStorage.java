// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.tree.IElementType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * SegmentArrayWithData storage based on the int array. It allows to store one int per segment.
 * It allows to pack {@link IElementType} index and state of the lexer for segment.
 */
@ApiStatus.Internal
public class IntBasedStorage extends IntArrayDataStorage {

  private static final Logger LOG = Logger.getInstance(IntBasedStorage.class);

  public IntBasedStorage() {
  }

  private IntBasedStorage(int[] data) {
    super(data);
  }

  @Override
  public int packData(@NotNull IElementType tokenType, int state, boolean isRestartableState) {
    int index = tokenType.getRegistryIndex();
    if (index < 0) {
      LOG.error(new IllegalArgumentException(
        "Token type " + tokenType + " is not registered and cannot be used in a lexer editor highlighter."));
    }
    return ((state & 0xFFFF) << 16) | (index & 0xFFFF);
  }

  @Override
  public int unpackStateFromData(int data) {
    return data >> 16;
  }

  @Override
  public @NotNull IElementType unpackTokenFromData(int data) {
    return IElementType.find(data & 0xFFFF);
  }

  /**
   * Returns {@code -1} for a subclass.
   */
  @Override
  public int unpackTokenIndexFromData(int data) {
    if (getClass() != IntBasedStorage.class) {
      return -1;
    }
    return (short)(data & 0xffff);
  }

  @Override
  public @NotNull DataStorage copy() {
    return new IntBasedStorage(myData);
  }

  @Override
  public @NotNull DataStorage createStorage() {
    return new IntBasedStorage();
  }
}
