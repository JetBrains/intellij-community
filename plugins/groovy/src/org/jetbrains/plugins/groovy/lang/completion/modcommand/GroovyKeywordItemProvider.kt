// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion.modcommand

import com.intellij.codeInsight.completion.simple.ParenthesesTailType
import com.intellij.modcompletion.CommonCompletionItem
import com.intellij.modcompletion.ModCompletionItemProvider
import com.intellij.modcompletion.ModCompletionResult
import com.intellij.openapi.util.text.MarkupText
import com.intellij.psi.PsiComment
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.groovy.lang.completion.GroovyCompletionData

/**
 * Groovy keywords for ModCompletion. The keywords and their tails come from [GroovyCompletionData],
 * the same source the classic completion uses.
 */
internal class GroovyKeywordItemProvider : ModCompletionItemProvider {

  override fun provideItems(context: ModCompletionItemProvider.CompletionContext, sink: ModCompletionResult) {
    val position = context.position
    if (PsiTreeUtil.getParentOfType(position, PsiComment::class.java, false) != null) return
    GroovyCompletionData.addGroovyKeywords(position) { keyword, tail ->
      val item = CommonCompletionItem(keyword)
        .withPresentation(MarkupText.builder().append(keyword, MarkupText.Kind.STRONG).build())
        .withTail(tail)
      // typed '(' must not be inserted again
      sink.accept(if (tail is ParenthesesTailType) item.withInsertCharacterSuppressed('(') else item)
    }
  }
}
