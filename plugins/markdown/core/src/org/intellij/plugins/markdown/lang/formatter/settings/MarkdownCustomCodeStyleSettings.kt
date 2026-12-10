// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.lang.formatter.settings

import com.intellij.configurationStore.Property
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CustomCodeStyleSettings
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.jdom.Element

@Suppress("PropertyName")
class MarkdownCustomCodeStyleSettings(settings: CodeStyleSettings) : CustomCodeStyleSettings(MarkdownLanguage.INSTANCE.id, settings) {
  @JvmField
  @field:Property(externalName = "min_lines_around_header")
  var MIN_BLANK_LINES_AROUND_HEADER: Int = 1

  @JvmField
  @field:Property(externalName = "max_lines_around_header")
  var MAX_BLANK_LINES_AROUND_HEADER: Int = 1


  @JvmField
  @field:Property(externalName = "min_lines_around_block_elements")
  var MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS: Int = 1

  @JvmField
  @field:Property(externalName = "max_lines_around_block_elements")
  var MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS: Int = 1


  @JvmField
  @field:Property(externalName = "min_lines_between_paragraphs")
  var MIN_BLANK_LINES_BETWEEN_PARAGRAPHS: Int = 1

  @JvmField
  @field:Property(externalName = "max_lines_between_paragraphs")
  var MAX_BLANK_LINES_BETWEEN_PARAGRAPHS: Int = 1

  //SPACES
  @JvmField
  var FORCE_ONE_SPACE_BETWEEN_WORDS: Boolean = true

  @JvmField
  var FORCE_ONE_SPACE_AFTER_HEADER_SYMBOL: Boolean = true

  @JvmField
  var FORCE_ONE_SPACE_AFTER_LIST_BULLET: Boolean = true

  @JvmField
  var FORCE_ONE_SPACE_AFTER_BLOCKQUOTE_SYMBOL: Boolean = true

  @JvmField
  var USE_FIXED_INDENTS_FOR_SUBLISTS: Boolean = true

  @JvmField
  var WRAP_TEXT_IF_LONG = true

  @JvmField
  var KEEP_LINE_BREAKS_INSIDE_TEXT_BLOCKS = true

  @JvmField
  var WRAP_TEXT_INSIDE_BLOCKQUOTES = true

  @JvmField
  var INSERT_QUOTE_ARROWS_ON_WRAP = true

  @JvmField
  var FORMAT_TABLES = true

  @JvmField
  var TABLE_STYLE: Int = TableStyle.ALIGNED.ordinal

  var tableStyle: TableStyle
    get() = TableStyle.entries[TABLE_STYLE]
    set(value) { TABLE_STYLE = value.ordinal }

  @JvmField
  var UNORDERED_LIST_MARKER: Int = UnorderedListMarker.KEEP.ordinal

  var unorderedListMarker: UnorderedListMarker
    get() = UnorderedListMarker.entries.getOrElse(UNORDERED_LIST_MARKER) { UnorderedListMarker.KEEP }
    set(value) { UNORDERED_LIST_MARKER = value.ordinal }

  @JvmField
  var ORDERED_LIST_MARKER: Int = OrderedListMarker.KEEP.ordinal

  var orderedListMarker: OrderedListMarker
    get() = OrderedListMarker.entries.getOrElse(ORDERED_LIST_MARKER) { OrderedListMarker.KEEP }
    set(value) { ORDERED_LIST_MARKER = value.ordinal }

  override fun readExternal(parentElement: Element) {
    super.readExternal(parentElement)
    val element = parentElement.getChild(tagName) ?: return
    val options = element.getChildren("option").associate { it.getAttributeValue("name") to it.getAttributeValue("value") }
    fun readLegacy(legacyName: String, name: String, setter: (Int) -> Unit) {
      if (name in options) return
      options[legacyName]?.toIntOrNull()?.let(setter)
    }
    // The legacy option names have the inverted meaning: "MAX_*" holds the minimum, and "MIN_*" holds the maximum.
    readLegacy("MAX_LINES_AROUND_HEADER", "MIN_BLANK_LINES_AROUND_HEADER") { MIN_BLANK_LINES_AROUND_HEADER = it }
    readLegacy("MIN_LINES_AROUND_HEADER", "MAX_BLANK_LINES_AROUND_HEADER") { MAX_BLANK_LINES_AROUND_HEADER = it }
    readLegacy("MAX_LINES_AROUND_BLOCK_ELEMENTS", "MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS") { MIN_BLANK_LINES_AROUND_BLOCK_ELEMENTS = it }
    readLegacy("MIN_LINES_AROUND_BLOCK_ELEMENTS", "MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS") { MAX_BLANK_LINES_AROUND_BLOCK_ELEMENTS = it }
    readLegacy("MAX_LINES_BETWEEN_PARAGRAPHS", "MIN_BLANK_LINES_BETWEEN_PARAGRAPHS") { MIN_BLANK_LINES_BETWEEN_PARAGRAPHS = it }
    readLegacy("MIN_LINES_BETWEEN_PARAGRAPHS", "MAX_BLANK_LINES_BETWEEN_PARAGRAPHS") { MAX_BLANK_LINES_BETWEEN_PARAGRAPHS = it }
  }
}
