// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/** A contiguous range of the text with one token type and one set of attributes. */
@ApiStatus.Internal
class Piece(
  val start: Int,
  val end: Int,
  val tokenType: IElementType?,
  val attributes: TextAttributes,
  val keys: Array<TextAttributesKey>,
)
