// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly.lsp

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.platform.lsp.api.customization.LspCompletionCustomizer
import com.intellij.platform.lsp.api.customization.LspCompletionDisabled
import com.intellij.platform.lsp.api.customization.LspCompletionSupport
import org.eclipse.lsp4j.CompletionItem

fun LspCompletionCustomizer.withPyreflyPresentation(): LspCompletionCustomizer = when (this) {
  is LspCompletionSupport -> PyreflyCompletionSupport(this)
  is LspCompletionDisabled -> this
}

private class PyreflyCompletionSupport(private val base: LspCompletionSupport) : LspCompletionSupport() {
  override fun shouldRunCodeCompletion(parameters: CompletionParameters): Boolean = base.shouldRunCodeCompletion(parameters)

  override fun renderLookupElement(item: CompletionItem, presentation: LookupElementPresentation) {
    base.renderLookupElement(item, presentation)
    val detail = item.detail ?: return
    if (item.labelDetails?.detail != null && item.labelDetails?.description != null) return
    val signature = parsePyreflySignature(detail)
    if (signature != null && item.labelDetails?.detail == null) {
      presentation.setTailText(signature.parameterNames.joinToString(", ", "(", ")"), true)
    }
    if (item.labelDetails?.description == null) {
      presentation.typeText = signature?.returnType ?: onOneLine(detail)
    }
  }
}

private class PyreflySignature(val parameterNames: List<String>, val returnType: String)

/** Pyrefly sends `def name(parameters) -> type: ...` or `(parameters) -> type`. Only the first overload appears in the lookup. */
private fun parsePyreflySignature(detail: String): PyreflySignature? {
  val text = detail.trimStart().removePrefix("@overload").trimStart()
  val open = when {
    text.startsWith("def ") -> text.indexOf('(')
    text.startsWith("(") -> 0
    else -> -1
  }
  if (open < 0) return null
  val parameters = splitParameters(text, open + 1) ?: return null
  val afterParameters = text.substring(parameters.end + 1).trimStart()
  if (!afterParameters.startsWith("->")) return null
  val returnType = onOneLine(afterParameters.removePrefix("->").substringBefore(": ..."))
  return PyreflySignature(parameters.texts.mapNotNull(::parameterName), returnType)
}

private class Parameters(val texts: List<String>, val end: Int)

/** A comma inside brackets or a string literal belongs to the parameter. */
private fun splitParameters(text: String, start: Int): Parameters? {
  val texts = ArrayList<String>()
  var depth = 0
  var quote: Char? = null
  var parameterStart = start
  var index = start
  while (index < text.length) {
    val char = text[index]
    when {
      quote != null -> when (char) {
        '\\' -> index++
        quote -> quote = null
      }
      char == '\'' || char == '"' -> quote = char
      char == '(' || char == '[' || char == '{' -> depth++
      char == ')' || char == ']' || char == '}' -> {
        if (depth == 0) {
          if (char != ')') return null
          texts.add(text.substring(parameterStart, index))
          return Parameters(texts, index)
        }
        depth--
      }
      char == ',' && depth == 0 -> {
        texts.add(text.substring(parameterStart, index))
        parameterStart = index + 1
      }
    }
    index++
  }
  return null
}

private fun parameterName(parameter: String): String? {
  val text = parameter.trim().trimStart('*')
  if (text.isEmpty() || text == "/") return null
  // Pyrefly can give the type of a callable without a parameter name.
  if (text.startsWith('(')) return onOneLine(text)
  return text.substringBefore(':').substringBefore('=').trimEnd()
}

private fun onOneLine(text: String): String {
  val trimmed = text.trim()
  if ('\n' !in trimmed && '\r' !in trimmed) return trimmed
  return buildString {
    for (line in trimmed.lineSequence()) {
      val part = line.trim()
      if (part.isEmpty()) continue
      if (isNotEmpty() && last() != '(' && part.first() != ')') append(' ')
      append(part)
    }
  }
}
