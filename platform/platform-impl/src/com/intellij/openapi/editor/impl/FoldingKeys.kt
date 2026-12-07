// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.Key
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object FoldingKeys {

  @JvmField
  val SELECT_REGION_ON_CARET_NEARBY: Key<Boolean> = Key.create("select.region.on.caret.nearby")

  /**
   * Marks a zombie: a fold region that `Necropolis` restored when the editor opened.
   * A new fold region that conflicts with a marked region replaces it and the other regions of its group.
   * A group that has a region without the mark blocks the new region.
   * A creation that fails removes no marked region.
   */
  @JvmField
  val ZOMBIE_REGION_KEY: Key<Boolean> = Key.create("zombie.fold.region")

  @JvmField
  val HIDE_GUTTER_RENDERER_FOR_COLLAPSED: Key<Boolean> = Key.create("FoldRegion.HIDE_GUTTER_RENDERER_FOR_COLLAPSED")

  @JvmField
  val PLACEHOLDER_ATTRIBUTES: Key<TextAttributesKey> = Key.create("folding.placeholder.attributes")

  /**
   * This key is needed for rendering inline completion.
   * Please see [com.intellij.codeInsight.inline.completion.render.InlineCompletionTextRenderManager].
   *
   * The problem it solves. When we render multiline inline completion, sometimes, we have symbols on the right, and they need to
   * be shifted to the bottom. For that, we fold the real symbols and draw the same ones in right locations using inlays.
   * We fold the symbols right after the caret at its position with the empty placeholder. Then, if a user types a symbol,
   * the IJ platform moves the caret to the end of the current line, because the folding is empty and it doesn't have a caret position.
   * This key forces the platform to consider the folding region as an additional caret position.
   */
  @JvmField
  val ADDITIONAL_CARET_POSITION_FOR_EMPTY_PLACEHOLDER: Key<Boolean> =
    Key.create("folding.additional.caret.position.for.empty.placeholder")
}
