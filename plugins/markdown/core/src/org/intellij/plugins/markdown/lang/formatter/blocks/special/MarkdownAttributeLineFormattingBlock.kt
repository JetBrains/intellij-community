// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.lang.formatter.blocks.special

import com.intellij.formatting.Block
import com.intellij.formatting.SpacingBuilder
import com.intellij.formatting.Wrap
import com.intellij.formatting.WrapType
import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.codeStyle.CodeStyleSettings
import org.intellij.plugins.markdown.lang.formatter.blocks.MarkdownFormattingBlock

/**
 * A line of [paragraph] that looks like an attribute list, such as `{.class #id key="value"}`.
 *
 * Markdown processors such as Goldmark apply such a line to the element before it.
 * The indentation of the line sets that element: a line with the indentation of a list applies to the list,
 * and a line with the indentation of the text of a list item does not.
 * So the formatter must not change the whitespace around this block.
 * The block has no children, so the formatter also does not wrap the line.
 *
 * @param range the range of the line in the file, without the whitespace around it
 */
internal class MarkdownAttributeLineFormattingBlock(
  paragraph: ASTNode,
  private val range: TextRange,
  settings: CodeStyleSettings,
  spacing: SpacingBuilder,
) : MarkdownFormattingBlock(paragraph, settings, spacing, alignment = null, wrap = Wrap.createWrap(WrapType.NONE, false)) {
  override fun getTextRange(): TextRange = range

  override fun buildChildren(): List<Block> = emptyList()
}
