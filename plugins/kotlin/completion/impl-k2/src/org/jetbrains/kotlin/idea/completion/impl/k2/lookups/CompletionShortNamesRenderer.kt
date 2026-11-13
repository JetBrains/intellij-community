// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.completion.impl.k2.lookups

import com.intellij.openapi.util.registry.Registry
import org.jetbrains.annotations.NonNls
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingOption
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.util.withExpandedTypeAliasComment
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.idea.util.withoutAnnotations
import org.jetbrains.kotlin.idea.util.withoutFunctionTypeParameterNames
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.renderer.render

internal object CompletionShortNamesRenderer {

    context(_: KaSession)
    fun renderFunctionalTypeParameters(functionalType: KaFunctionType): String = functionalType.parameterTypes.joinToString(
        prefix = "(",
        postfix = ")",
    ) { it.renderVerbose() }

    context(_: KaSession)
    fun renderVariable(variable: KaVariableSignature<*>): String {
        return renderReceiver(variable)
    }

    context(_: KaSession)
    private fun renderReceiver(variable: KaVariableSignature<*>): String {
        val receiverType = variable.receiverType ?: return ""
        return receiverType.renderVerbose() + "."
    }

    context(_: KaSession)
    fun renderFunctionParameters(
        parameters: List<KaVariableSignature<KaValueParameterSymbol>>,
    ): @NonNls String = parameters.joinToString(
        prefix = "(",
        postfix = ")",
    ) { renderFunctionParameter(it) }

    context(_: KaSession)
    fun renderTrailingFunction(
        trailingFunctionSignature: KaVariableSignature<KaValueParameterSymbol>,
        trailingFunctionType: KaFunctionType,
    ): @NonNls String = buildString {
        append(" { ")
        appendParameter(
            parameterName = trailingFunctionSignature.name,
            parameterType = trailingFunctionType,
        )
        append(" }")
    }

    context(_: KaSession)
    private fun renderFunctionParameter(
        parameter: KaVariableSignature<KaValueParameterSymbol>,
    ): @NonNls String = buildString {
        val symbol = parameter.symbol

        if (symbol.isVararg) {
            append("vararg ")
        }
        appendParameter(
            parameterName = parameter.name,
            parameterType = parameter.returnType.takeUnless { it is KaErrorType } ?: symbol.returnType,
        )

        if (symbol.hasDeclaredDefaultValue) {
            append(" = ...")
        }
    }

    context(_: KaSession)
    private fun <A : Appendable> A.appendParameter(
        parameterName: Name,
        parameterType: KaType,
    ): A = apply {
        append(parameterName.render())
        append(": ")
        append(parameterType.renderVerbose())
    }

    @KaExperimentalApi
    val renderer: KaRenderer = KaRenderer.withShortNames.copy { withoutFunctionTypeParameterNames() }

    @KaExperimentalApi
    val rendererVerbose: KaRenderer = renderer.copy { withExpandedTypeAliasComment() }

    /**
     * [rendererVerbose] that does not read the annotations of a type.
     *
     * The renderer puts a function type in parentheses if the annotations option gives an annotation for it.
     * The option gives none, so a function type gets parentheses only for its nullability.
     */
    @KaExperimentalApi
    val rendererVerboseWithoutAnnotations: KaRenderer = rendererVerbose.copy {
        withoutAnnotations()
        set(KaRenderingOption.Annotations) { emptyList() }
    }
}

context(_: KaSession)
internal fun KaType.renderVerbose(): @NonNls String {
    val renderer = if (Registry.`is`("kotlin.k2.completion.render.type.annotations", true)) {
        CompletionShortNamesRenderer.rendererVerbose
    }
    else {
        CompletionShortNamesRenderer.rendererVerboseWithoutAnnotations
    }
    return renderer.renderToString(this)
}
