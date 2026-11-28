// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

/**
 * What {@link TextLayoutCache} knows about a document line: its layout, or {@link #LEFT_TO_RIGHT_TEXT}.
 * The cache keeps null for a line that it knows nothing about.
 */
sealed interface DocumentLineState permits DocumentLineLayout, DocumentLineState.LeftToRightText {
  /**
   * The state of a line that has no layout, and whose text needs no bidi analysis.
   */
  LeftToRightText LEFT_TO_RIGHT_TEXT = new LeftToRightText();

  final class LeftToRightText implements DocumentLineState {
    private LeftToRightText() {
    }
  }
}
