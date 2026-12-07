// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsights.impl.base

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.isNullable
import org.jetbrains.kotlin.idea.search.KotlinSearchUsagesSupport.SearchUtils.isOverridable
import org.jetbrains.kotlin.load.java.JSPECIFY_NULLABLE_ANNOTATION_FQ_NAME
import org.jetbrains.kotlin.load.java.JSPECIFY_OLD_NULLABLE_ANNOTATION_FQ_NAME
import org.jetbrains.kotlin.name.JvmStandardClassIds.TRANSIENT_ANNOTATION_FQ_NAME
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

object ReturnTypeNullabilityUtil {
    context(_: KaSession)
    fun hasOnlyNonNullableReturns(element: KtCallableDeclaration): Boolean {
        if (element.isOverridable() || hasJvmTransientAnnotation(element)) return false

        val actualReturnTypes = when (element) {
            is KtNamedFunction -> {
                val bodyExpression = element.bodyExpression ?: return false
                val actualReturnTypes = actualReturnTypes(bodyExpression, element)
                actualReturnTypes
            }

            is KtProperty -> {
                val initializer = element.initializer
                val getter = element.accessors.singleOrNull { it.isGetter }
                val getterBody = getter?.bodyExpression

                buildList {
                    if (initializer != null) addAll(actualReturnTypes(initializer, element))
                    if (getterBody != null) addAll(actualReturnTypes(getterBody, getter))
                }
            }

            else -> return false
        }

        if (actualReturnTypes.isEmpty()) return false
        if (actualReturnTypes.any { (expression, type) ->
                type.isNullable || type.carriesJSpecifyNullableAnnotation() || expression.isIndexAccessOnSafeCall()
            }) return false

        return true
    }
}

/**
 * Whether this expression is an index access on a safe call, as in `a?.b[0]` or `a?.b[0][1]`.
 */
private fun KtExpression.isIndexAccessOnSafeCall(): Boolean {
    var current: KtExpression? = this
    while (current != null) {
        current = when (current) {
            is KtSafeQualifiedExpression -> return true
            is KtArrayAccessExpression -> current.arrayExpression
            else -> null
        }
    }
    return false
}

context(_: KaSession)
private fun KaType.carriesJSpecifyNullableAnnotation() = annotations.classIds.any {
    val fqName = it.asSingleFqName()
    fqName == JSPECIFY_NULLABLE_ANNOTATION_FQ_NAME || fqName == JSPECIFY_OLD_NULLABLE_ANNOTATION_FQ_NAME
}

context(_: KaSession)
private fun actualReturnTypes(
    expression: KtExpression,
    declaration: KtDeclaration,
): List<Pair<KtExpression, KaType>> {
    val returnedExpressions = expression.collectDescendantsOfType<KtReturnExpression> {
        it.resolveSuccessfulSymbol() == declaration.symbol
    }.mapNotNull { it.returnedExpression }

    val expressions = if (expression is KtBlockExpression) returnedExpressions else returnedExpressions + expression
    return expressions.mapNotNull { returned -> returned.expressionType?.let { returned to it } }
}

context(_: KaSession)
private fun hasJvmTransientAnnotation(declaration: KtCallableDeclaration): Boolean {
    val symbol = (declaration.symbol as? KaPropertySymbol)?.backingFieldSymbol ?: return false
    return symbol.annotations.any {
        it.classId?.asSingleFqName() == TRANSIENT_ANNOTATION_FQ_NAME
    }
}
