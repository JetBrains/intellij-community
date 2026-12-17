// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("HtmlContextKinds")

package com.intellij.polySymbols.html

import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName

/**
 * The [com.intellij.polySymbols.context.PolyContext] kind that selects the language of an HTML file,
 * and of the HTML template data of a template file.
 *
 * The kind is separate from the `framework` kind, so a template engine can take the language of a file
 * and keep the symbols of the web framework.
 * - The id of a web framework, such as `vue`, gives the HTML dialect of that framework.
 * - [HTML_TEMPLATE_LANGUAGE_HTML] gives plain HTML.
 * - Another value belongs to another plugin, for example the context name of a server template language.
 *   The plugin that registers the value gives the language.
 * - Without a value, the web framework of the `framework` kind selects the HTML dialect.
 *
 * The backend sends the value to the split-mode frontend, so a language substitutor that reads the kind
 * gives the same language on both sides.
 */
const val KIND_HTML_TEMPLATE_LANGUAGE: PolyContextKind = "html-template-language"

/**
 * The value of [KIND_HTML_TEMPLATE_LANGUAGE] that gives plain HTML.
 */
const val HTML_TEMPLATE_LANGUAGE_HTML: PolyContextName = "html"
