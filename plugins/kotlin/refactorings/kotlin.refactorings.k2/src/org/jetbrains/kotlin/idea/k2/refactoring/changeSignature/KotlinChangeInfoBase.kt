// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.refactoring.changeSignature.ChangeInfo
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.allChildren

interface KotlinChangeInfoBase: ChangeInfo {
    fun isReceiverTypeChanged(): Boolean

    fun isVisibilityChanged(): Boolean

    fun getOldParameterIndex(oldParameterName: String): Int?

    fun isValueParameterRemoved(): Boolean

    /** Returns true when a retained value parameter gets a new type. Receivers and context parameters are not checked. */
    fun isValueParameterRetyped(): Boolean

    val aNewReturnType: String?

    val aNewVisibility: KaSymbolVisibility
    val oldReceiverInfo: KotlinParameterInfo?

    var receiverParameterInfo: KotlinParameterInfo?
    var primaryPropagationTargets: Collection<PsiElement>

    override fun getNewParameters(): Array<out KotlinParameterInfo>

    fun getNewParametersSignatureWithoutParentheses(
        inheritedCallable: KtCallableDeclaration?,
        baseFunction: PsiElement,
        isInherited: Boolean
    ): String {
        val signatureParameters = newParameters.filter { it != receiverParameterInfo && !it.isContextParameter }

        val isLambda = inheritedCallable is KtFunctionLiteral
        if (isLambda && signatureParameters.size == 1 && !signatureParameters[0].requiresExplicitType(inheritedCallable)) {
            return signatureParameters[0].getDeclarationSignature(inheritedCallable, baseFunction, isInherited).text
        }

        return joinParametersKeepingTrailingComments(signatureParameters.map {
            it.getDeclarationSignature(inheritedCallable, baseFunction, isInherited)
        })
    }
}

/**
 * Joins the texts of [parameters] with `, `. The comments at the end of a parameter that is not the last go after its comma, followed by
 * a line break, and are deleted from that parameter.
 *
 * For example, `val a: String // parameter comment` and `i: Int = 1` give:
 * ```
 * val a: String, // parameter comment
 * i: Int = 1
 * ```
 */
internal fun joinParametersKeepingTrailingComments(parameters: List<KtParameter>): String = buildString {
    val indices = parameters.indices
    val lastIndex = indices.last
    indices.forEach { index ->
        val parameter = parameters[index]
        if (index == lastIndex) {
            append(parameter.text)
        } else {
            val lastCommentsOrWhiteSpaces =
                parameter.allChildren.toList().reversed().takeWhile { it is PsiComment || it is PsiWhiteSpace }
            if (lastCommentsOrWhiteSpaces.any { it is PsiComment }) {
                val commentsText = lastCommentsOrWhiteSpaces.reversed().joinToString(separator = "") { it.text }
                lastCommentsOrWhiteSpaces.forEach { it.delete() }
                append("${parameter.text},$commentsText\n")
            } else {
                append("${parameter.text}, ")
            }
        }
    }
}