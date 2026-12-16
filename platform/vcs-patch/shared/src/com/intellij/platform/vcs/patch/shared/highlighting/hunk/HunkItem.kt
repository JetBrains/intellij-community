// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType

/** An item of a hunk section: a range of the text that gets pieces. */
internal sealed interface HunkItem {
  val start: Int
  val end: Int
}

/**
 * A line of a hunk without its line break.
 * The range from [start] to [contentStart] is the prefix of the line. In a viewer, the prefix is empty.
 * [tokenType] is the token type of the prefix and of the part of the line without a language token.
 */
internal class HunkLine(
  val kind: HunkLineKind,
  override val start: Int,
  val contentStart: Int,
  override val end: Int,
  val tokenType: IElementType? = null,
) : HunkItem

/** A line with fixed keys, such as the no-newline marker. */
internal class HunkMarker(
  val tokenType: IElementType,
  override val start: Int,
  override val end: Int,
  val keys: Array<TextAttributesKey>,
) : HunkItem

/**
 * The line breaks after a line, or a separator line. The gap gets empty attributes and no key.
 * [tokenType] is the token type of its piece. An empty line of a counted hunk is a gap with the token type of a context line.
 */
internal class HunkGap(
  override val start: Int,
  override val end: Int,
  val tokenType: IElementType = TokenType.WHITE_SPACE,
) : HunkItem
