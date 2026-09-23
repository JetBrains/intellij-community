// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("CodeBlockIndents")

package com.intellij.codeInsight.daemon.impl

import com.intellij.openapi.util.NlsContexts
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal fun trimCodeBlockIndents(html: @NlsContexts.Tooltip String): @NlsContexts.Tooltip String {
  val document = Jsoup.parseBodyFragment(html)
  val codeTexts = document.select("pre").mapNotNull { it.codeText() }
  if (codeTexts.isEmpty()) return html

  codeTexts.forEach { it.text(it.wholeText.trimIndent()) }
  document.outputSettings().prettyPrint(false)
  @Suppress("HardCodedStringLiteral")
  return document.body().html()
}

private fun Element.codeText(): TextNode? {
  val code = children().singleOrNull()?.takeIf { it.normalName() == "code" } ?: this
  return code.childNodes().singleOrNull() as? TextNode
}
