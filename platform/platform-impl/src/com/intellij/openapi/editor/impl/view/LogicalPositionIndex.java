// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

/**
 * Converts between offsets and logical positions in one document text with one tab size.
 * <p>
 * An index is immutable. A method that changes an index returns a new index, and this index keeps its answers.
 * Any thread can use an index without a lock.
 */
final class LogicalPositionIndex {
  private final @NotNull DocumentText document;
  private final int tabSize;
  private final @NotNull LogicalLinesTree lines;

  LogicalPositionIndex(@NotNull DocumentText initialDocument, int initialTabSize) {
    this(initialDocument, initialTabSize, LogicalLinesTree.unknown(initialDocument.lineCount()));
  }

  private LogicalPositionIndex(@NotNull DocumentText document, int tabSize, @NotNull LogicalLinesTree lines) {
    this.document = document;
    this.tabSize = tabSize;
    this.lines = lines;
  }

  @NotNull LogicalPosition offsetToLogicalPosition(int offset) {
    int textLength = document.length();
    if (offset <= 0 || textLength == 0) {
      return new LogicalPosition(0, 0);
    }
    int clampedOffset = Math.min(offset, textLength);
    int line = document.lineNumber(clampedOffset);
    int column = columns(line).offsetToLogicalColumn(document, tabSize, line, clampedOffset);
    return new LogicalPosition(line, column);
  }

  int offsetToLogicalColumn(int line, int intraLineOffset) {
    if (line < 0 || line >= document.lineCount()) {
      return 0;
    }
    int offset = document.lineStartOffset(line) + intraLineOffset;
    return columns(line).offsetToLogicalColumn(document, tabSize, line, offset);
  }

  int logicalPositionToOffset(@NotNull LogicalPosition pos) {
    if (pos.line >= document.lineCount()) {
      return document.length();
    }
    return columns(pos.line).logicalColumnToOffset(document, tabSize, pos.line, pos.column);
  }

  @NotNull DocumentText document() {
    return document;
  }

  int tabSize() {
    return tabSize;
  }

  @NotNull String dumpState() {
    try {
      validateState();
      return "valid";
    } catch (Exception e) {
      rethrowControlFlowException(e);
      return "invalid (" + e.getMessage() + ")";
    }
  }

  /**
   * Returns an index of {@code newDocument} with {@code newTabSize}.
   * The result is this index when the document and the tab size do not change.
   */
  @NotNull LogicalPositionIndex reset(@NotNull DocumentText newDocument, int newTabSize) {
    if (newDocument != document) {
      return new LogicalPositionIndex(newDocument, newTabSize);
    }
    if (newTabSize == tabSize) {
      return this;
    }
    return new LogicalPositionIndex(document, newTabSize, lines.withTrivialColumnsOnly());
  }

  /**
   * Returns an index of {@code newDocument}.
   * {@code newDocument} must be the document of this index after {@code event}.
   */
  @NotNull LogicalPositionIndex applyDocumentChange(@NotNull DocumentText newDocument, @NotNull DocumentEvent event) {
    checkDocumentChange(newDocument, event);
    int offset = event.getOffset();
    int startLine = newDocument.lineNumber(offset);
    int oldLineCount = adjustedLineNumber(document, offset + event.getOldLength()) - startLine + 1;
    int newLineCount = adjustedLineNumber(newDocument, offset + event.getNewLength()) - startLine + 1;
    boolean trivial = isSimpleText(event.getNewFragment()) && lines.isTrivial(startLine, startLine + oldLineCount);
    if (trivial && oldLineCount == newLineCount) {
      return new LogicalPositionIndex(newDocument, tabSize, lines);
    }
    var newLines = lines.replaceLines(startLine, oldLineCount, newLineCount, trivial);
    return new LogicalPositionIndex(newDocument, tabSize, newLines);
  }

  @VisibleForTesting
  void validateState() {
    lines.validateState(document, tabSize);
  }

  private @NotNull LogicalColumns columns(int line) {
    return lines.columns(document, tabSize, line);
  }

  private void checkDocumentChange(@NotNull DocumentText newDocument, @NotNull DocumentEvent event) {
    int expectedLength = document.length() - event.getOldLength() + event.getNewLength();
    if (newDocument.length() != expectedLength) {
      throw new IllegalArgumentException(
        "The new document length " + newDocument.length() + " does not match the event, expected " + expectedLength
      );
    }
  }

  /**
   * Returns the line of {@code offset}, or -1 in the empty text, which has no lines.
   */
  private static int adjustedLineNumber(@NotNull DocumentText document, int offset) {
    return document.length() == 0 ? -1 : document.lineNumber(offset);
  }

  /**
   * Returns true when the logical column of each character of {@code text} is its offset.
   */
  private static boolean isSimpleText(@NotNull CharSequence text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\t' || Character.MIN_SURROGATE <= c && c <= Character.MAX_SURROGATE) {
        return false;
      }
    }
    return true;
  }
}
