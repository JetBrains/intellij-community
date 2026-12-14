// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/** The kind of a line of a hunk. */
@ApiStatus.Internal
enum class HunkLineKind {
  CONTEXT, ADDED, REMOVED, CHANGED;

  companion object {
    /** Returns the kind of a hunk line token of [PatchTokenTypes], or null for another token type. */
    internal fun of(tokenType: IElementType?): HunkLineKind? = when (tokenType) {
      PatchTokenTypes.CONTEXT_LINE -> CONTEXT
      PatchTokenTypes.ADDED_LINE -> ADDED
      PatchTokenTypes.REMOVED_LINE -> REMOVED
      PatchTokenTypes.CHANGED_LINE -> CHANGED
      else -> null
    }
  }
}
