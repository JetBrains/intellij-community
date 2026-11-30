// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.PlainTextTokenTypes
import com.intellij.psi.tree.IElementType

/**
 * A highlighter with one plain text token for the whole text. It records the start offset of each iterator.
 */
internal class RecordingHighlighter(text: CharSequence) : EmptyEditorHighlighter(TextAttributes()) {
  val iteratorStartOffsets = mutableListOf<Int>()

  init {
    setText(text)
  }

  override fun createIterator(startOffset: Int): HighlighterIterator {
    iteratorStartOffsets.add(startOffset)
    val iterator = super.createIterator(startOffset)
    return object : HighlighterIterator by iterator {
      override fun getTextAttributesKeys(): Array<TextAttributesKey> = iterator.textAttributesKeys

      override fun getTokenType(): IElementType = PlainTextTokenTypes.PLAIN_TEXT
    }
  }
}
