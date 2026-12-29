// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The leaf of a [PatchTokenTypes.ADDED_LINE], [PatchTokenTypes.REMOVED_LINE] or [PatchTokenTypes.CONTEXT_LINE] token.
 *
 * [getTextOffset] is the offset of the first non-blank character after the prefix of the line.
 * The Ctrl hover of Go to Declaration highlights the leaf from [getTextOffset]. So the link starts
 * at the content of the line, not at its prefix or indentation. A blank line gives the line start,
 * and so does the line-break token of an empty counted line.
 */
@ApiStatus.Internal
class PatchHunkLineElement(type: IElementType, text: CharSequence) : LeafPsiElement(type, text) {
  override fun getTextOffset(): Int {
    val text = chars
    if (text.isEmpty() || StringUtil.isLineBreak(text[0])) return startOffset
    for (index in 1 until text.length) {
      if (!text[index].isWhitespace()) return startOffset + index
    }
    return startOffset
  }
}
