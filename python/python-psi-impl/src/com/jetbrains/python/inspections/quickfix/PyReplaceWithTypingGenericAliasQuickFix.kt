// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix

import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.codeInsight.imports.AddImportHelper
import com.jetbrains.python.codeInsight.imports.AddImportHelper.ImportPriority
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyElementGenerator
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import org.jetbrains.annotations.ApiStatus

/**
 * Replaces the generic class of a subscription, such as `list[int]` or `collections.deque[int]`,
 * with its [alias] in `typing`, such as `List[int]` or `Deque[int]`.
 */
@ApiStatus.Internal
class PyReplaceWithTypingGenericAliasQuickFix(private val alias: String) : PsiUpdateModCommandQuickFix() {
  override fun getFamilyName(): String = PyPsiBundle.message("QFIX.replace.with.typing.alias")

  override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
    if (element !is PySubscriptionExpression) return
    val refExpr = element.operand as? PyReferenceExpression ?: return

    val languageLevel = LanguageLevel.forElement(element)
    val priority = if (languageLevel.isAtLeast(LanguageLevel.PYTHON35)) ImportPriority.THIRD_PARTY else ImportPriority.BUILTIN
    AddImportHelper.addOrUpdateFromImportStatement(element.containingFile, "typing", alias, null, priority, element)
    val newRefExpr = PyElementGenerator.getInstance(project).createExpressionFromText(languageLevel, alias)
    refExpr.replace(newRefExpr)
  }
}
