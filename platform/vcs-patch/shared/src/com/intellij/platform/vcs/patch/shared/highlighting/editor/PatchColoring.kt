// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import org.jetbrains.annotations.ApiStatus

/** The line backgrounds of a structure walk: in the editor of a patch file, or in a fence of another document. */
@ApiStatus.Internal
enum class PatchColoring {
  /** Each hunk line gets the background of its kind. */
  EDITOR,

  /**
   * The host, such as a Markdown fence, paints its own background under the patch.
   * A context line gets no background, so it keeps the background of the host.
   */
  FENCE;

  /** Returns the background key of a hunk line kind, or null for no background. */
  internal fun backgroundKeyOf(kind: HunkLineKind): TextAttributesKey? {
    val key = PatchHighlighterColors.keyOf(kind)
    return if (this == FENCE && key == PatchHighlighterColors.CONTEXT_LINE) null else key
  }}
