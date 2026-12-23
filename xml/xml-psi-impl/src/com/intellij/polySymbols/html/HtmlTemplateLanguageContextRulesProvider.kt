// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.html

import com.intellij.polySymbols.context.StaticPolyContextRulesProvider

/**
 * Declares the name [HTML_TEMPLATE_LANGUAGE_HTML] of [KIND_HTML_TEMPLATE_LANGUAGE].
 * The name has no condition, so only a `.jb-context` file selects it.
 * The plugin of a web framework or of a template language declares its own names.
 */
internal class HtmlTemplateLanguageContextRulesProvider : StaticPolyContextRulesProvider({
  contextKind(KIND_HTML_TEMPLATE_LANGUAGE) {
    contextName(HTML_TEMPLATE_LANGUAGE_HTML) {}
  }
})
