// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.tree.IElementType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SegmentArrayWithData storage based on the int array. It allows to store one int per segment.
 * It allows to pack {@link IElementType} index and state of the lexer for segment.
 * <p>
 * The storage keeps 16 bits of the index and 16 bits of the state. It implements the deprecated {@code int} set of
 * {@link DataStorage}.
 *
 * @deprecated the storage keeps only 16 bits of the index and 16 bits of the state.
 * If a {@code LexerEditorHighlighter} overrides {@code createStorage()} only to return this class, delete the override.
 * The default storage keeps the full index. For a {@link com.intellij.lexer.RestartableLexer}, it also keeps the full state.
 * If the highlighter needs its own storage, implement the {@code long} set of {@link DataStorage}.
 * IJPL-255661 deletes this class.
 */
@Deprecated
@SuppressWarnings("deprecation")
@ApiStatus.Internal
public class IntBasedStorage extends IntArrayDataStorage {

  private static final Logger LOG = Logger.getInstance(IntBasedStorage.class);
  private static final AtomicBoolean ourWideIndexReported = new AtomicBoolean();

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
    else if (index > 0xFFFF && ourWideIndexReported.compareAndSet(false, true)) {
      LOG.warn("Token type " + tokenType + " has the index " + index + ", which is above 65 535. " +
               getClass().getName() + " keeps 16 bits of the index, so the token reads back as a wrong type. " +
               "Delete the override of LexerEditorHighlighter.createStorage() that returns this class, " +
               "or implement the long set of DataStorage.");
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
  public int unpackTokenIndex(long data) {
    if (getClass() != IntBasedStorage.class) {
      return -1;
    }
    return (int)data & 0xFFFF;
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
