// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.FontSizeEm;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.util.Arrays;

/**
 * Keeps the attributes of the steps without effects of the iterations that share it, see {@link IterationState}.
 * The steps with the same colors, font type, font families and font size in em share one flyweight.
 * The colors, the font families and the font size in em match by identity, so a lookup needs no {@code equals}.
 * Not thread-safe. The iterations that share a cache must run on one thread.
 */
@ApiStatus.Internal
public final class IterationAttributesCache {
  private static final int SLOTS = 64; // a power of two
  private static final int PROBES = 4;

  private TextAttributes @Nullable [] slots; // the first apply creates it
  private boolean empty = true;

  /**
   * Drops all attributes. The array of the slots stays for the next paint.
   */
  public void clear() {
    TextAttributes[] attributes = slots;
    if (!empty && attributes != null) {
      Arrays.fill(attributes, null);
      empty = true;
    }
  }

  /**
   * Gives {@code target} the attributes without effects of the arguments. It takes them from the cache when the cache has them.
   */
  void apply(
    @NotNull TextAttributes target,
    @Nullable Color foreground,
    @Nullable Color background,
    @FontStyle int fontType,
    @Nullable FontFamilies fontFamilies,
    @Nullable FontSizeEm fontSizeEm
  ) {
    TextAttributes[] attributes = slots;
    if (attributes == null) {
      attributes = new TextAttributes[SLOTS];
      slots = attributes;
    }
    int hash = (((System.identityHashCode(foreground) * 31 + System.identityHashCode(background)) * 31 +
                 System.identityHashCode(fontFamilies)) * 31 + System.identityHashCode(fontSizeEm)) * 31 + fontType;
    int home = (hash ^ (hash >>> 16)) & (SLOTS - 1);
    int free = -1;
    for (int probe = 0; probe < PROBES; probe++) {
      int slot = (home + probe) & (SLOTS - 1);
      TextAttributes cached = attributes[slot];
      if (cached == null) {
        free = slot;
        break;
      }
      if (cached.getForegroundColor() == foreground &&
          cached.getBackgroundColor() == background &&
          cached.getFontType() == fontType &&
          cached.getFontFamilies() == fontFamilies &&
          cached.getFontSizeEm() == fontSizeEm) {
        target.copyFrom(cached);
        return;
      }
    }
    target.setAttributesNoCache(
      foreground,
      background,
      null,
      null,
      null,
      fontType,
      fontFamilies,
      fontSizeEm
    );
    attributes[free >= 0 ? free : home] = target.clone();
    empty = false;
  }
}
