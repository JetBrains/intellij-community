// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;


/**
 * Introduced within IDEA-183815 Capability to add a content between code lines in the editor
 */
final class MarginPositions {
  private final float[] x;
  private final int[] y; // the top of the line box of each visual line, and last the y where the margin below these lines starts
  private final int[] height; // the height of the line box of each visual line, the last entry has no use

  MarginPositions(int size) {
    x = new float[size];
    y = new int[size];
    height = new int[size];
  }

  float[] x() {
    return x;
  }

  int[] y() {
    return y;
  }

  int[] height() {
    return height;
  }
}
