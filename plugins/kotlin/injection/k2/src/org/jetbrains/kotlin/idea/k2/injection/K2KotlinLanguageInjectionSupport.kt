// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.injection.KotlinLanguageInjectionSupportBase
import org.jetbrains.kotlin.idea.util.addAnnotation
import org.jetbrains.kotlin.idea.util.findAnnotation
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.resolution.KtResolvableCall

internal class K2KotlinLanguageInjectionSupport: KotlinLanguageInjectionSupportBase() {
    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun findAnnotationTarget(host: KtElement): KtModifierListOwner? {
        var expression = host as? KtExpression ?: return super.findAnnotationTarget(host)
        while (true) {
            val parent = expression.parent
            expression = when {
                parent is KtCollectionLiteralExpression -> parent
                parent is KtParenthesizedExpression -> parent
                parent is KtDotQualifiedExpression && parent.receiverExpression == expression &&
                        (parent.selectorExpression as? KtCallExpression)?.findTrimIndentHandler() != null -> parent
                else -> break
            }
        }

        val argument = expression.parent as? KtValueArgument ?: return super.findAnnotationTarget(host)
        val call = argument.parent.parent as? KtResolvableCall ?: return null
        return allowAnalysisOnEdt {
            analyze(argument) {
                call.tryResolveCall()?.single?.function?.valueArgumentMapping?.get(expression)?.symbol?.psi as? KtParameter
            }
        }
    }

    override fun KtModifierListOwner.findAnnotation(name: FqName): KtAnnotationEntry? =
        findAnnotation(ClassId.topLevel(name))

    override fun KtModifierListOwner.addAnnotation(name: FqName, templateString: String) {
        addAnnotation(ClassId.topLevel(name), templateString, whiteSpaceText = if (this is KtParameter) " " else "\n")
    }

    override fun getPatternClasses(): Array<Class<KotlinPatterns>> = arrayOf(KotlinPatterns::class.java)
}