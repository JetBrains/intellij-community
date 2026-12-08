// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.formatting

import com.intellij.formatting.IndentInfo
import com.intellij.lang.properties.PropertiesLanguage
import com.intellij.lang.properties.psi.impl.PropertyValueImpl
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.impl.source.codeStyle.PostFormatProcessor

/**
 * Writes the indentation of each continuation line in a property value with the indent options of the file.
 *
 * The value token holds this indentation, so the formatting model does not change it.
 * `java.util.Properties` ignores the whitespace at the start of a continuation line, so the value does not change.
 */
internal class PropertiesContinuationIndentPostFormatProcessor : PostFormatProcessor {
  override fun processElement(source: PsiElement, settings: CodeStyleSettings): PsiElement {
    val indentOptions = getIndentOptions(source.containingFile, settings) ?: return source
    if (source is PropertyValueImpl) {
      return reindent(source, source.textRange, indentOptions)
    }
    for (value in findValues(source, source.textRange)) {
      reindent(value, source.textRange, indentOptions)
    }
    return source
  }

  override fun processText(source: PsiFile, rangeToReformat: TextRange, settings: CodeStyleSettings): TextRange {
    val indentOptions = getIndentOptions(source, settings) ?: return rangeToReformat
    var delta = 0
    for (value in findValues(source, rangeToReformat)) {
      val oldLength = value.textLength
      delta += reindent(value, rangeToReformat, indentOptions).textLength - oldLength
    }
    return rangeToReformat.grown(delta)
  }

  override fun isWhitespaceOnly(): Boolean = true
}

private fun getIndentOptions(file: PsiFile?, settings: CodeStyleSettings): IndentOptions? {
  if (file == null || !file.language.isKindOf(PropertiesLanguage.INSTANCE)) return null
  return settings.getIndentOptionsByFile(file)
}

/**
 * Returns the multiline values in [range], from the last to the first.
 * A change of a value moves only the values after it, so the offsets of the next values stay correct.
 */
private fun findValues(root: PsiElement, range: TextRange): List<PropertyValueImpl> {
  return SyntaxTraverser.psiTraverser(root)
    .filter(PropertyValueImpl::class.java)
    .filter { it.textContains('\n') && it.textRange.intersects(range) }
    .toList()
    .asReversed()
}

private fun reindent(value: PropertyValueImpl, range: TextRange, indentOptions: IndentOptions): PsiElement {
  val text = value.text
  val startOffset = value.textRange.startOffset
  val result = StringBuilder(text.length)
  var i = 0
  while (i < text.length) {
    val c = text[i++]
    result.append(c)
    // the lexer puts a line break into a value only after a line continuation
    if (c != '\n') continue
    val indentStart = i
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    val indent = text.substring(indentStart, i)
    result.append(if (range.contains(startOffset + indentStart)) convertIndent(indent, indentOptions) else indent)
  }
  val newText = result.toString()
  return if (newText == text) value else value.replaceWithText(newText).psi
}

private fun convertIndent(indent: String, indentOptions: IndentOptions): String {
  val tabSize = indentOptions.TAB_SIZE.coerceAtLeast(1)
  var width = 0
  for (c in indent) {
    width = if (c == '\t') (width / tabSize + 1) * tabSize else width + 1
  }
  return IndentInfo(0, width, 0).generateNewWhiteSpace(indentOptions)
}
