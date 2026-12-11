// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import it.unimi.dsi.fastutil.ints.Int2ObjectRBTreeMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * What {@link TextLayoutCache} knows about each logical line of its text, see {@link DocumentLineState}.
 * A line without a state is a line that the cache knows nothing about.
 * Not thread-safe. Use it only on the thread of its cache.
 */
abstract sealed class DocumentLineStates permits DocumentLineStates.Dense, DocumentLineStates.Sparse {
  /**
   * Gives the number of logical lines of the text.
   */
  abstract int lineCount();

  abstract @Nullable DocumentLineState get(int line);

  abstract void set(int line, @Nullable DocumentLineState state);

  /**
   * Replaces each state of the lines from {@code startLine} to {@code endLine} with the result of {@code replacement}.
   * A line without a state keeps none.
   */
  abstract void replaceAll(int startLine, int endLine, @NotNull UnaryOperator<DocumentLineState> replacement);

  /**
   * Moves the lines after {@code oldEndLine} so that they follow {@code newEndLine}.
   * The lines that this adds have no state. Each state of a line that this removes goes to {@code removed}.
   */
  abstract void moveLinesAfter(int oldEndLine, int newEndLine, @NotNull Consumer<@Nullable DocumentLineState> removed);

  /**
   * Keeps a state for each line of the text.
   */
  static final class Dense extends DocumentLineStates {
    private final ArrayList<DocumentLineState> states;

    Dense(int lineCount) {
      states = new ArrayList<>(Collections.nCopies(lineCount, null));
    }

    @Override
    int lineCount() {
      return states.size();
    }

    @Override
    @Nullable DocumentLineState get(int line) {
      return states.get(line);
    }

    @Override
    void set(int line, @Nullable DocumentLineState state) {
      states.set(line, state);
    }

    @Override
    void replaceAll(int startLine, int endLine, @NotNull UnaryOperator<DocumentLineState> replacement) {
      for (int line = startLine; line <= endLine; line++) {
        DocumentLineState state = states.get(line);
        if (state != null) {
          states.set(line, replacement.apply(state));
        }
      }
    }

    @Override
    void moveLinesAfter(int oldEndLine, int newEndLine, @NotNull Consumer<@Nullable DocumentLineState> removed) {
      if (oldEndLine < newEndLine) {
        states.addAll(oldEndLine + 1, Collections.nCopies(newEndLine - oldEndLine, null));
      } else if (oldEndLine > newEndLine) {
        List<DocumentLineState> removedStates = states.subList(newEndLine + 1, oldEndLine + 1);
        removedStates.forEach(removed);
        removedStates.clear();
      }
    }
  }

  /**
   * Keeps only the lines that have a state.
   * So the memory and the work of a change grow with these lines, and not with the lines of the text.
   */
  static final class Sparse extends DocumentLineStates {
    private final Int2ObjectRBTreeMap<DocumentLineState> states = new Int2ObjectRBTreeMap<>();
    private int lineCount;

    Sparse(int lineCount) {
      this.lineCount = lineCount;
    }

    @Override
    int lineCount() {
      return lineCount;
    }

    @Override
    @Nullable DocumentLineState get(int line) {
      return states.get(line);
    }

    @Override
    void set(int line, @Nullable DocumentLineState state) {
      if (state == null) {
        states.remove(line);
      } else {
        states.put(line, state);
      }
    }

    @Override
    void replaceAll(int startLine, int endLine, @NotNull UnaryOperator<DocumentLineState> replacement) {
      if (startLine > endLine) {
        return;
      }
      IntList lines = new IntArrayList(states.subMap(startLine, endLine + 1).keySet());
      for (int i = 0; i < lines.size(); i++) {
        int line = lines.getInt(i);
        set(line, replacement.apply(states.get(line)));
      }
    }

    @Override
    void moveLinesAfter(int oldEndLine, int newEndLine, @NotNull Consumer<@Nullable DocumentLineState> removed) {
      int lineDelta = newEndLine - oldEndLine;
      if (lineDelta == 0) {
        return;
      }
      if (lineDelta < 0) {
        IntList removedLines = new IntArrayList(states.subMap(newEndLine + 1, oldEndLine + 1).keySet());
        for (int i = 0; i < removedLines.size(); i++) {
          removed.accept(states.remove(removedLines.getInt(i)));
        }
      }
      Int2ObjectRBTreeMap<DocumentLineState> movedStates = new Int2ObjectRBTreeMap<>(states.tailMap(oldEndLine + 1));
      IntList movedLines = new IntArrayList(movedStates.keySet());
      for (int i = 0; i < movedLines.size(); i++) {
        states.remove(movedLines.getInt(i));
      }
      for (var entry : movedStates.int2ObjectEntrySet()) {
        states.put(entry.getIntKey() + lineDelta, entry.getValue());
      }
      lineCount += lineDelta;
    }
  }
}
