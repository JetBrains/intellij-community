// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.lang.formatter

import com.intellij.formatting.SpacingBuilder
import com.intellij.psi.TokenType
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.tree.TokenSet
import com.intellij.util.applyIf
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.intellij.plugins.markdown.lang.MarkdownTokenTypeSets
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.formatter.blocks.MarkdownFormattingBlock
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings


/**
 * Spacing model for Markdown files.
 *
 * It defines which elements should have blank-lines around, which should
 * be prepended with spaces and so on.
 *
 * Note, that Spacing model works only with [TokenType.WHITE_SPACE] elements,
 * if you need to format something INSIDE you should break it into few
 * [MarkdownFormattingBlock]
 *
 * As a source of inspiration following styleguides were used:
 * * [Google Markdown code style](https://github.com/google/styleguide/blob/gh-pages/docguide/style.md)
 * * [The Arctic Ice Studio Markdown code style](https://github.com/arcticicestudio/styleguide-markdown)
 */
internal object MarkdownSpacingBuilder {
  fun get(settings: CodeStyleSettings): SpacingBuilder {
    val markdown = settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java)
    val table = TokenSet.create(MarkdownElementTypes.TABLE)
    val minLinesBetweenTableAndHeader = maxOf(markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS, markdown.MIN_BLANK_LINES_AROUND_HEADER)

    return SpacingBuilder(settings, MarkdownLanguage.INSTANCE)
      //CODE
      .aroundInside(MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      .aroundInside(MarkdownElementTypes.CODE_BLOCK, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)

      //TABLE
      .betweenInside(table, MarkdownTokenTypeSets.ATX_HEADERS, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(minLinesBetweenTableAndHeader, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      .betweenInside(MarkdownTokenTypeSets.ATX_HEADERS, table, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(minLinesBetweenTableAndHeader, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      .aroundInside(MarkdownElementTypes.TABLE, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)

      //LISTS
      //we can't enforce one line between lists since from commonmark perspective
      //one-line break does not break lists, but considered as a space between items
      //a forced marker merges adjacent lists of one kind, so a new blank line would make the merged list loose
      .applyIf(markdown.unorderedListMarker.bullet != null) {
        between(MarkdownElementTypes.UNORDERED_LIST, MarkdownElementTypes.UNORDERED_LIST)
          .spacing(0, 0, 1, true, markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      }
      .applyIf(markdown.orderedListMarker.delimiter != null) {
        between(MarkdownElementTypes.ORDERED_LIST, MarkdownElementTypes.ORDERED_LIST)
          .spacing(0, 0, 1, true, markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      }
      .between(MarkdownTokenTypeSets.LISTS, MarkdownTokenTypeSets.LISTS).blankLines(markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)
      .aroundInside(MarkdownTokenTypeSets.LISTS, MarkdownElementTypes.LIST_ITEM).blankLines(0)
      //but we can enforce one line around LISTS
      .aroundInside(MarkdownTokenTypeSets.LISTS, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS, markdown.MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS)

      .applyIf(markdown.FORCE_ONE_SPACE_AFTER_LIST_BULLET) {
        between(MarkdownTokenTypeSets.LIST_MARKERS, MarkdownElementTypes.PARAGRAPH).spaces(1)
      }


      //HEADINGS
      .aroundInside(MarkdownTokenTypeSets.ATX_HEADERS, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_AROUND_HEADER, markdown.MAX_BLANK_LINES_AROUND_HEADER)

      .applyIf(markdown.FORCE_ONE_SPACE_AFTER_HEADER_SYMBOL) {
        between(MarkdownTokenTypes.ATX_HEADER, MarkdownTokenTypes.ATX_CONTENT).spaces(1)
      }

      //BLOCKQUOTES
      .applyIf(markdown.FORCE_ONE_SPACE_AFTER_BLOCKQUOTE_SYMBOL) {
        after(MarkdownTokenTypes.BLOCK_QUOTE).spaces(1)
      }

      //LINKS
      .between(MarkdownElementTypes.LINK_DEFINITION, MarkdownElementTypes.LINK_DEFINITION).blankLines(0)
      .before(MarkdownElementTypes.LINK_DEFINITION).blankLines(1)

      // Ensure there is a single line after frontmatter header
      .after(MarkdownElementTypes.FRONT_MATTER_HEADER)
      .blankLines(1)

      //PARAGRAPHS
      .betweenInside(MarkdownElementTypes.PARAGRAPH, MarkdownElementTypes.PARAGRAPH, MarkdownElementTypes.MARKDOWN_FILE_ELEMENT_TYPE)
      .blankLinesRange(markdown.MIN_BLANK_LINES_BETWEEN_PARAGRAPHS, markdown.MAX_BLANK_LINES_BETWEEN_PARAGRAPHS)
      .apply {
        val spaces = if (markdown.FORCE_ONE_SPACE_BETWEEN_WORDS) 1 else Integer.MAX_VALUE
        between(MarkdownTokenTypes.TEXT, MarkdownTokenTypes.TEXT)
          .spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownElementTypes.STRONG).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownElementTypes.EMPH).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownElementTypes.STRIKETHROUGH).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownElementTypes.HIGHLIGHT).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownElementTypes.CODE_SPAN).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownElementTypes.CODE_SPAN, MarkdownTokenTypes.TEXT).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.TEXT, MarkdownTokenTypes.LPAREN).spacing(1, spaces, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
        between(MarkdownTokenTypes.LPAREN, MarkdownTokenTypes.TEXT).spacing(0, 0, 0, markdown.KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS, 0)
      }
  }

  private fun SpacingBuilder.RuleBuilder.blankLinesRange(minBlankLines: Int, maxBlankLines: Int): SpacingBuilder {
    return spacing(0, 0, minBlankLines + 1, false, maxBlankLines)
  }
}
