// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.lang.formatter.blocks

import com.intellij.formatting.Alignment
import com.intellij.formatting.Block
import com.intellij.formatting.ChildAttributes
import com.intellij.formatting.Indent
import com.intellij.formatting.Spacing
import com.intellij.formatting.SpacingBuilder
import com.intellij.formatting.Wrap
import com.intellij.lang.ASTNode
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.formatter.common.AbstractBlock
import com.intellij.psi.formatter.common.InjectedLanguageBlockBuilder
import com.intellij.psi.formatter.common.MultiFragmentInjectedLanguageBlockBuilder
import com.intellij.psi.formatter.common.SettingsAwareBlock
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.text.CharArrayUtil
import org.intellij.plugins.markdown.injection.MarkdownCodeFenceUtils
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.intellij.plugins.markdown.lang.MarkdownTokenTypeSets
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.formatter.blocks.MarkdownTextUtil.isCjk
import org.intellij.plugins.markdown.lang.formatter.blocks.special.MarkdownWrappingFormattingBlock
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings
import org.intellij.plugins.markdown.lang.psi.util.children
import org.intellij.plugins.markdown.lang.psi.util.hasType
import org.intellij.plugins.markdown.lang.psi.util.parents

private fun ASTNode.isBlockQuoteContinuationMarker(): Boolean = elementType == MarkdownTokenTypes.BLOCK_QUOTE

private val PRE_TAG = Regex("<(/?)pre(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)

private val HTML_TOKENS = TokenSet.create(MarkdownTokenTypes.HTML_BLOCK_CONTENT, MarkdownTokenTypes.HTML_TAG)

private fun findPreContentRanges(file: PsiFile): List<TextRange> {
  return CachedValuesManager.getCachedValue(file) {
    CachedValueProvider.Result.create(collectPreContentRanges(file), file)
  }
}

private fun collectPreContentRanges(file: PsiFile): List<TextRange> {
  val result = ArrayList<TextRange>()
  var contentStart = -1
  for (token in SyntaxTraverser.astTraverser(file.node).traverse().filter { it.hasType(HTML_TOKENS) }) {
    for (match in PRE_TAG.findAll(token.chars)) {
      val isClosing = match.groupValues[1].isNotEmpty()
      if (!isClosing && contentStart == -1) {
        contentStart = token.startOffset + match.range.last + 1
      }
      else if (isClosing && contentStart != -1) {
        result.add(TextRange(contentStart, token.startOffset + match.range.first))
        contentStart = -1
      }
    }
  }
  return result
}

/**
 * Formatting block used by markdown plugin
 *
 * It defines alignment equal for all block on the same line, and new for inner lists
 *
 * @param quoteMarkerAlignment the alignment of a `>` marker inside this block.
 * When it is `null`, the marker gets the alignment that the `align` function of [MarkdownBlocks.create] returns.
 */
internal open class MarkdownFormattingBlock(
  node: ASTNode,
  private val settings: CodeStyleSettings,
  protected val spacing: SpacingBuilder,
  alignment: Alignment? = null,
  wrap: Wrap? = null,
  protected val quoteMarkerAlignment: Alignment? = null,
) : AbstractBlock(node, wrap, alignment), SettingsAwareBlock {

  companion object {
    private val NON_ALIGNABLE_LIST_ELEMENTS = TokenSet.orSet(MarkdownTokenTypeSets.LIST_MARKERS, MarkdownTokenTypeSets.LISTS)
    private val TEXT_SEPARATED_INLINE_ELEMENTS = TokenSet.create(
      MarkdownElementTypes.EMPH,
      MarkdownElementTypes.STRONG,
      MarkdownElementTypes.STRIKETHROUGH,
      MarkdownElementTypes.HIGHLIGHT,
      MarkdownElementTypes.CODE_SPAN,
      MarkdownTokenTypes.LPAREN,
      MarkdownTokenTypes.RPAREN
    )
  }

  override fun getSettings(): CodeStyleSettings = settings

  protected fun obtainCustomSettings(): MarkdownCustomCodeStyleSettings {
    return settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java)
  }

  override fun isLeaf(): Boolean = subBlocks.isEmpty()

  /**
   * The Markdown lexer folds a nested list item's leading indentation into its `LIST_BULLET`/`LIST_NUMBER` token
   * (e.g. `"  - "`), so a list / list-item block would otherwise start inside the line's indentation. Trim that
   * leading whitespace here so the block starts at its real content; otherwise offset-based consumers such as
   * indent auto-detection (`FormatterBasedLineIndentInfoBuilder`) undercount the indent of nested list lines.
   */
  private val actualTextRange by lazy(LazyThreadSafetyMode.PUBLICATION) {
    val range = node.textRange
    if (node.elementType == MarkdownElementTypes.LIST_ITEM || node.elementType in MarkdownTokenTypeSets.LISTS) {
      val leading = CharArrayUtil.shiftForward(node.chars, 0, " \t")
      if (1 <= leading && leading < range.length) {
        return@lazy TextRange(range.startOffset + leading, range.endOffset)
      }
    }
    range
  }

  override fun getTextRange(): TextRange = actualTextRange

  override fun getSpacing(child1: Block?, child2: Block): Spacing? {
    if (child1 != null && isInsidePreContent(child1.textRange.endOffset, child2.textRange.startOffset)) {
      return Spacing.getReadOnlySpacing()
    }
    if (node.elementType == MarkdownElementTypes.CODE_FENCE) {
      return Spacing.getReadOnlySpacing()
    }
    // The spaces after a `>` inside a list set the list nesting of that line
    if ((node.elementType == MarkdownElementTypes.LIST_ITEM || node.elementType in MarkdownTokenTypeSets.LISTS)
        && (child1 as? AbstractBlock)?.node?.isBlockQuoteContinuationMarker() == true) {
      return Spacing.getReadOnlySpacing()
    }
    val result = spacing.getSpacing(this, child1, child2)
    if (result != null && isTextGluedToInline(child1, child2)) {
      return Spacing.createSpacing(0, 0, 0, false, 0)
    }
    if (result != null && isBetweenCjkText(child1, child2)) {
      val markdown = obtainCustomSettings()
      val maxSpaces = if (markdown.FORCE_ONE_SPACE_BETWEEN_WORDS) 1 else Integer.MAX_VALUE
      return Spacing.createSpacing(0, maxSpaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
    }
    return result
  }

  private fun isInsidePreContent(gapStart: Int, gapEnd: Int): Boolean {
    return findPreContentRanges(node.psi.containingFile).any { it.startOffset <= gapStart && gapEnd <= it.endOffset }
  }

  private fun isBetweenCjkText(child1: Block?, child2: Block): Boolean {
    val node1 = (child1 as? AbstractBlock)?.node ?: return false
    val node2 = (child2 as? AbstractBlock)?.node ?: return false
    if (node1.elementType != MarkdownTokenTypes.TEXT || node2.elementType != MarkdownTokenTypes.TEXT) return false
    val end = child1.textRange.endOffset - node1.startOffset
    val start = child2.textRange.startOffset - node2.startOffset
    return Character.codePointBefore(node1.chars, end).isCjk() && Character.codePointAt(node2.chars, start).isCjk()
  }

  private fun isTextGluedToInline(child1: Block?, child2: Block): Boolean {
    val node1 = (child1 as? AbstractBlock)?.node ?: return false
    val node2 = (child2 as? AbstractBlock)?.node ?: return false
    val areAdjacent = child1.textRange.endOffset == child2.textRange.startOffset
    return areAdjacent && isTextAndInlineElementPair(node1, node2)
  }

  private fun isTextAndInlineElementPair(node1: ASTNode, node2: ASTNode): Boolean {
    return when {
      node1.elementType == MarkdownTokenTypes.TEXT -> node2.elementType in TEXT_SEPARATED_INLINE_ELEMENTS
      node2.elementType == MarkdownTokenTypes.TEXT -> node1.elementType in TEXT_SEPARATED_INLINE_ELEMENTS
      else -> false
    }
  }

  override fun getIndent(): Indent? {
    if (node.elementType in MarkdownTokenTypeSets.LISTS && node.parents(withSelf = false).any { it.elementType == MarkdownElementTypes.LIST_ITEM }) {
      val listItemParent = node.parents(withSelf = false).firstOrNull { it.elementType == MarkdownElementTypes.LIST_ITEM }
      if (listItemParent != null && listItemParent.children().any { it.elementType == MarkdownElementTypes.TABLE }) {
        return Indent.getNoneIndent()
      }
      val listMarker = listItemParent?.children()?.firstOrNull { it.elementType in MarkdownTokenTypeSets.LIST_MARKERS }
      if (obtainCustomSettings().USE_FIXED_INDENTS_FOR_SUBLISTS) {
        val indentSize = settings.getCommonSettings(MarkdownLanguage.INSTANCE).indentOptions?.INDENT_SIZE ?: 0
        val markerWidth = listMarker?.text?.length ?: 0
        return if (markerWidth > indentSize) Indent.getSpaceIndent(markerWidth) else Indent.getNormalIndent()
      }
      return listMarker?.text?.length?.let(Indent::getSpaceIndent) ?: Indent.getNormalIndent()
    }
    return Indent.getNoneIndent()
  }

  /**
   *  Get indent for new formatting block, that will be created when user will start typing after enter
   *  In general `getChildAttributes` defines where to move caret after enter.
   *  Other changes (for example, adding of `>` for blockquote) are handled by MarkdownEnterHandler
   */
  override fun getChildAttributes(newChildIndex: Int): ChildAttributes {
    return MarkdownEditingAligner.calculateChildAttributes(subBlocks.getOrNull(newChildIndex - 1))
  }

  override fun createInjectedLanguageBlockBuilder(settings: CodeStyleSettings): InjectedLanguageBlockBuilder {
    return if (MarkdownCodeFenceUtils.isCodeFence(node)) {
      MarkdownInjectedLanguageBlockBuilder(settings)
    }
    else {
      super.createInjectedLanguageBlockBuilder(settings)
    }
  }

  override fun buildChildren(): List<Block> {
    if (!node.canBeFormatted()) {
      return emptyList()
    }
    val newAlignment = Alignment.createAlignment()
    return when (node.elementType) {
      //Code fence alignment is not supported for now because of manipulator problems
      // and the fact that when end of code fence is in blockquote -- parser
      // would treat blockquote as a part of code fence end token
      MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_SPAN -> emptyList()
      MarkdownElementTypes.FRONT_MATTER_HEADER -> emptyList()
      MarkdownElementTypes.ADMONITION -> emptyList()
      MarkdownElementTypes.LIST_ITEM -> {
        val hasTableChild = node.children().any { it.elementType == MarkdownElementTypes.TABLE }
        val nonAlignable = if (hasTableChild) MarkdownTokenTypeSets.LIST_MARKERS else NON_ALIGNABLE_LIST_ELEMENTS
        MarkdownBlocks.create(node.children(), settings, spacing) {
          if (it.elementType in nonAlignable || it.isBlockQuoteContinuationMarker()) alignment else newAlignment
        }.toList()
      }
      MarkdownElementTypes.PARAGRAPH, MarkdownElementTypes.CODE_BLOCK -> {
        MarkdownBlocks.create(node.children(), settings, spacing) { alignment ?: newAlignment }.toList()
      }
      MarkdownElementTypes.BLOCK_QUOTE -> {
        val quoteAlignment = alignment ?: newAlignment
        MarkdownBlocks.filterFromWhitespaces(node.children()).map {
          if (alignsTextOf(it)) {
            MarkdownWrappingFormattingBlock(settings, spacing, it, quoteAlignment,
                                            contentAlignment = Alignment.createAlignment(), quoteMarkerAlignment = quoteAlignment)
          }
          else {
            MarkdownBlocks.create(it, settings, spacing) { quoteAlignment }
          }
        }.toList()
      }
      else -> {
        MarkdownBlocks.create(node.children(), settings, spacing, quoteMarkerAlignment) { alignment }.toList()
      }
    }
  }

  /**
   * Tells if the text of [child], a child of this block quote, aligns to the column after the `>` markers.
   * Only a paragraph that wraps and a quote outside a container other than a block quote get it.
   */
  private fun alignsTextOf(child: ASTNode): Boolean {
    return child.elementType == MarkdownElementTypes.PARAGRAPH
           && MarkdownBlocks.shouldWrapText(child, settings)
           && obtainCustomSettings().INSERT_QUOTE_ARROWS_ON_WRAP
           && node.parents(withSelf = false).all { it.elementType == MarkdownElementTypes.BLOCK_QUOTE || it.treeParent == null }
  }

  private fun ASTNode.canBeFormatted(): Boolean {
    return parents(withSelf = true).none { it.hasType(MarkdownElementTypes.TABLE_CELL) }
  }
}

private class MarkdownInjectedLanguageBlockBuilder(settings: CodeStyleSettings) : MultiFragmentInjectedLanguageBlockBuilder(settings) {
  override fun addInjectedBlocks(
    result: MutableList<in Block>,
    injectionHost: ASTNode,
    wrap: Wrap?,
    alignment: Alignment?,
    indent: Indent?
  ): Boolean {
    val host = injectionHost.psi
    val injectedFiles = InjectedLanguageManager.getInstance(host.project).getInjectedPsiFiles(host).orEmpty()
    if (injectedFiles.any { PsiTreeUtil.hasErrorElements(it.first) }) return false
    if (injectedFiles.distinctBy { it.first }.size > 1) return false
    return super.addInjectedBlocks(result, injectionHost, wrap, alignment, indent)
  }

  override fun createBlockBeforeInjection(
    node: ASTNode,
    wrap: Wrap?,
    alignment: Alignment?,
    indent: Indent?,
    range: TextRange
  ): Block? {
    return super.createBlockBeforeInjection(node, null, null, indent, range)
  }

  override fun createBlockAfterInjection(
    node: ASTNode,
    wrap: Wrap?,
    alignment: Alignment?,
    indent: Indent?,
    range: TextRange
  ): Block {
    return super.createBlockAfterInjection(node, null, null, indent, range)
  }
}
