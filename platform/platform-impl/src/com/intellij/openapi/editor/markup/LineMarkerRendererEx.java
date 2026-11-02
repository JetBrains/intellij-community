/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.openapi.editor.markup;

import com.intellij.openapi.editor.Editor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Rectangle;

public interface LineMarkerRendererEx extends LineMarkerRenderer {
  enum Position {LEFT, RIGHT, CUSTOM}
  
  /**
   * Determines where in gutter the line marker should be rendered.
   *
   * LEFT - to the left of icon area
   * RIGHT - to the right of icon area
   * CUSTOM - over whole gutter area
   * If renderer does not implement LineMarkerRendererEx the RIGHT position will be used.
   *
   * Corresponding rectangle will be passed to renderer in {@link #paint(Editor, Graphics, Rectangle)} method.
   * <p>
   * Returned value shouldn't change for the lifetime of {@link RangeHighlighter}. If there's a need to change the position, highlighter
   * should be recreated.
   */
  @NotNull
  Position getPosition();

  /**
   * Determine whether the line marker should be rendered on sticky lines panel.
   */
  @ApiStatus.Internal
  @ApiStatus.Experimental
  default boolean isSticky() {
    return false;
  }

  /**
   * Returns the background painted under the line numbers, or {@code null} if the renderer does not fill that area.
   * The diff gutter uses this color to blend transparent line numbers before it draws the text.
   */
  @ApiStatus.Internal
  default @Nullable Color getLineNumbersBackgroundColor(@NotNull Editor editor) {
    return null;
  }
}
