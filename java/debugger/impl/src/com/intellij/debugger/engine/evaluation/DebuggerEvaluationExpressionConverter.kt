// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine.evaluation

import com.intellij.debugger.ui.impl.watch.DebuggerTreeNodeExpression
import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.psi.PsiCodeFragment
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.ApiStatus

/**
 * Creates a [TextWithImports] for the target language from a Java [PsiElement] produced by the debugger tree evaluation chain.
 */
@ApiStatus.Internal
interface DebuggerEvaluationExpressionConverter {
  fun convert(psiExpression: PsiElement): TextWithImports?

  /**
   * Returns the text that evaluates the value of the watch [fragment] in this language, or `null` if the children of the watch get no
   * evaluation expression. The engine builds a child's Java expression on the placeholder [DebuggerTreeNodeExpression.WATCH_ROOT_NAME];
   * a converter that returns non-null text here must replace that placeholder with [DebuggerTreeNodeExpression.WATCH_ROOT_KEY] in [convert].
   */
  fun watchRootText(fragment: PsiCodeFragment): String? = null

  companion object {
    private val EP_NAME: LanguageExtension<DebuggerEvaluationExpressionConverter> =
      LanguageExtension("com.intellij.debugger.evaluationExpressionConverter")

    @JvmStatic
    fun forLanguage(language: Language): DebuggerEvaluationExpressionConverter? = EP_NAME.forLanguage(language)
  }
}
