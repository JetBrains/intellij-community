// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsight.utils

import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.psiUtil.visibilityModifierType

object ValueClassMemberGenerationUtils {

    /**
     * @property visibilityModifier the visibility of the `componentN` function of a non-public property.
     * A protected property gets `private`, because a value class is final.
     */
    data class Parameter(
        val name: String,
        val typeText: String,
        val overrideComponentN: Boolean = false,
        val visibilityModifier: String? = null,
    )

    fun KtClass.isFullValueClass(): Boolean =
        isValue() && !isInline() &&
                languageVersionSettings.supportsFeature(LanguageFeature.FullValueClasses) &&
                KotlinPsiHeuristics.findAnnotation(this, StandardKotlinNames.Jvm.JvmInline) == null

    /**
     * Whether this is an inline value class that can declare `equals` and `hashCode`.
     * Such a class declares the typed `equals(other: C): Boolean`, not `equals(other: Any?)`.
     */
    fun KtClass.isInlineValueClassWithCustomEquals(): Boolean =
        isValue() &&
                !isFullValueClass() &&
                languageVersionSettings.supportsFeature(LanguageFeature.CustomEqualsInValueClasses)

    fun KtClass.generationParameters(needsOverride: (Int) -> Boolean = { false }) : List<Parameter>? {
        val parameters = primaryConstructorParameters
        if (parameters.isEmpty()) return null
        return parameters.withIndex().map { (index, parameter) ->
            val name = parameter.nameIdentifier?.text ?: return null
            val typeText = parameter.typeReference?.text ?: return null
            val visibilityModifier = when (val modifier = parameter.visibilityModifierType()) {
                null, KtTokens.PUBLIC_KEYWORD -> null
                KtTokens.PROTECTED_KEYWORD -> KtTokens.PRIVATE_KEYWORD.value
                else -> modifier.value
            }
            Parameter(name, typeText, needsOverride(index), visibilityModifier)
        }
    }

    fun KtClass.copyFunctionText(parameters: List<Parameter>): String? {
        val className = nameIdentifier?.text ?: return null
        val typeParameterNames = typeParameters.map { it.nameIdentifier?.text ?: return null }
        val typeArguments = typeParameterNames.takeIf { it.isNotEmpty() }
            ?.joinToString(prefix = "<", postfix = ">")
            .orEmpty()
        val classNameWithTypeArguments = className + typeArguments
        val parameterList = parameters.joinToString { "${it.name}: ${it.typeText} = this.${it.name}" }
        val argumentList = parameters.joinToString { it.name }
        return "fun copy($parameterList): $classNameWithTypeArguments = $classNameWithTypeArguments($argumentList)"
    }

    fun componentFunctionText(index: Int, parameter: Parameter): String {
        val text = "operator fun component$index(): ${parameter.typeText} = ${parameter.name}"
        if (parameter.overrideComponentN) return "override $text"
        return parameter.visibilityModifier?.let { "$it $text" } ?: text
    }
}
