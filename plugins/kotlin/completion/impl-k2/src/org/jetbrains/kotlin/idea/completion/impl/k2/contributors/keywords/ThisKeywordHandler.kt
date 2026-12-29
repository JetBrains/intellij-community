// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.completion.impl.k2.contributors.keywords

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaImplicitReceiver
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.types.upperBoundIfFlexible
import org.jetbrains.kotlin.idea.completion.KeywordLookupObject
import org.jetbrains.kotlin.idea.completion.createKeywordElement
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSectionContext
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.renderVerbose
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.ExpectedTypeWeigher
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.ExpectedTypeWeigher.matchesExpectedType
import org.jetbrains.kotlin.idea.completion.implCommon.keywords.CompletionKeywordHandler
import org.jetbrains.kotlin.idea.completion.labelNameToTail
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.psiUtil.findLabelAndCall

internal class ThisKeywordHandler(
    private val prefixMatcher: PrefixMatcher,
    private val sectionContext: K2CompletionSectionContext<*>,
) : CompletionKeywordHandler<KaSession>(KtTokens.THIS_KEYWORD) {

    context(_: KaSession)
    override fun createLookups(
        parameters: CompletionParameters,
        expression: KtExpression?,
        lookup: LookupElement,
        project: Project,
    ): Collection<LookupElement> {
        if (expression == null) {
            // for completion in secondary constructor delegation call
            return listOf(lookup)
        }

        val result = mutableListOf<LookupElement>()
        val receivers = parameters.originalFile
            .let { it as? KtFile } // todo is used in K1; check if it happens
            ?.scopeContext(expression)
            ?.implicitReceivers
            ?: return listOf(lookup)

        receivers.forEachIndexed { index, receiver ->
            if (!canReferenceSymbolByThis(parameters, receiver.ownerSymbol)) {
                return@forEachIndexed
            }
            // only add label when `receiver` can't be called with `this` without label
            val labelName = if (index != 0 || prefixMatcher.prefix.startsWith(KtTokens.THIS_KEYWORD.value + "@")) {
                getThisLabelBySymbol(receiver.ownerSymbol)
            } else null

            val lookupElement = createThisLookupElement(receiver, labelName)
            // We do this here rather than in the [ExpectedTypeWeigher] to avoid duplicate work and having
            // to reconstruct the receiver targets there.
            lookupElement.matchesExpectedType = context(sectionContext) {
                sectionContext.expectedTypes.minOfOrNull {
                    ExpectedTypeWeigher.matchExpressionType(receiver.type, it.upperBoundIfFlexible())
                }
            }
            result += lookupElement
        }

        return result
    }

    context(_: KaSession)
    private fun canReferenceSymbolByThis(parameters: CompletionParameters, symbol: KaSymbol): Boolean {
        if (symbol !is KaClassSymbol) return true
        if (symbol.classKind != KaClassKind.COMPANION_OBJECT) return true
        val companionPsi = symbol.psi as? KtClassOrObject ?: return true
        return parameters.offset in companionPsi.textRange
    }

    context(_: KaSession)
    private fun createThisLookupElement(receiver: KaImplicitReceiver, labelName: Name?): LookupElement {
        return createKeywordElement(KtTokens.THIS_KEYWORD.value, labelName.labelNameToTail(), lookupObject = KeywordLookupObject())
            .withTypeText(receiver.type.renderVerbose())
    }

    context(_: KaSession)
    private fun getThisLabelBySymbol(symbol: KaSymbol): Name? = when {
        symbol is KaNamedSymbol && !symbol.name.isSpecial -> symbol.name
        symbol is KaAnonymousFunctionSymbol -> {
            val psi = symbol.psi as KtFunctionLiteral
            psi.findLabelAndCall().first
        }

        else -> null
    }
}