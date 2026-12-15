// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.inline.codeInliner

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.impl.PsiMultiReference
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

fun buildCodeToInline(
    declaration: KtDeclaration,
    bodyOrInitializer: KtExpression,
    isBlockBody: Boolean,
    builder: AbstractCodeToInlineBuilder,
    preserveReturn: Boolean = false,
): CodeToInline? {
    val expressionMapper: (KtExpression) -> Pair<KtExpression?, List<KtExpression>>? = if (isBlockBody) {
        fun(bodyOrInitializer: KtExpression): Pair<KtExpression?, List<KtExpression>>? {

            val statements = (bodyOrInitializer as? KtBlockExpression)?.statements ?: listOf(bodyOrInitializer)

            val returnStatements = bodyOrInitializer.collectReturnStatements(declaration)

            val lastReturn = statements.lastOrNull() as? KtReturnExpression
            if (returnStatements.any { it != lastReturn }) {
                return null
            }

            val mainExpression = if (preserveReturn) lastReturn else lastReturn?.returnedExpression
            return mainExpression to statements.dropLast(returnStatements.size)
        }
    } else {
        { it to emptyList() }
    }

    return builder.prepareCodeToInlineWithAdvancedResolution(
        bodyOrExpression = bodyOrInitializer,
        expressionMapper = expressionMapper,
    )
}

internal fun KtExpression.collectReturnStatements(declaration: KtDeclaration): List<KtReturnExpression> =
    collectDescendantsOfType<KtReturnExpression> {
        val function = it.getStrictParentOfType<KtFunction>()
        if (function != null && function != declaration) return@collectDescendantsOfType false
        it.getLabelName().let { label -> label == null || label == declaration.name }
    }

fun Editor.findSimpleNameReference(): PsiReference? {
    val reference = TargetElementUtil.findReference(this, caretModel.offset) ?: return null
    return when {
        reference.element.language != KotlinLanguage.INSTANCE -> reference
        reference is KtSimpleNameReference -> reference
        reference is PsiMultiReference -> reference.references.firstNotNullOfOrNull { it as? KtSimpleNameReference }
        else -> null
    }
}
