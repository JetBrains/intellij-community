// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.injection

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.lang.Language
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageAliases
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser

internal class PowerShellCodeFenceLanguageProvider : CodeFenceLanguageProvider {
  override fun getLanguageByInfoString(infoString: String): Language? {
    if (CodeFenceLanguageAliases.findRegisteredEntry(CodeFenceLanguageGuesser.languageOf(infoString)) == "PowerShell") {
      return PowerShellRunnerLanguage
    }
    return null
  }

  override fun getCompletionVariantsForInfoString(parameters: CompletionParameters): List<LookupElement> = emptyList()

}

private object PowerShellRunnerLanguage : Language("PowerShell", false)