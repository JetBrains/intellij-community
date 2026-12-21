// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2.weighers

import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentsOfType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.lifetime.withValidityAssertion
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.completion.impl.k2.context.getOriginalDeclarationOrSelf
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

/**
 * Cache for contextual symbols, i.e. symbols which are overridden by callables containing current position.
 */
internal class ContextualSymbolsCache private constructor(private val symbolsContainingPosition: Map<Name, List<KaCallableSymbol>>) {
    private val contextualOverriddenSymbols: MutableMap<Name, Set<KaCallableSymbol>> = mutableMapOf()

    context(session: KaSession)
    fun symbolIsPresentInContext(symbol: KaCallableSymbol): Boolean = session.withValidityAssertion {
        if (symbol !is KaNamedSymbol) return false

        val symbols = symbolsContainingPosition[symbol.name].orEmpty()
        if (symbol in symbols) return true

        val overriddenSymbols = contextualOverriddenSymbols.getOrPut(symbol.name) {
            symbols.flatMap { it.allOverriddenSymbols }.toSet()
        }

        return symbol.fakeOverrideOriginal in overriddenSymbols
    }

    context(session: KaSession)
    operator fun contains(name: Name): Boolean = session.withValidityAssertion { name in symbolsContainingPosition }

    companion object {
        context(_: KaSession)
        fun create(
            elementInCompletionFile: PsiElement,
            originalFile: KtFile,
        ): ContextualSymbolsCache {
            if (elementInCompletionFile.parent !is KtSimpleNameExpression) {
                return ContextualSymbolsCache(emptyMap())
            }

            val symbolsContainingPosition = elementInCompletionFile.parentsOfType<KtCallableDeclaration>()
                .filterNot { it is KtParameter }
                .map { getOriginalDeclarationOrSelf(it, originalFile) }
                .map { it.symbol }
                .filterIsInstance<KaCallableSymbol>()
                .filter { it is KaNamedSymbol }
                .groupBy { (it as KaNamedSymbol).name }
            return ContextualSymbolsCache(symbolsContainingPosition)
        }
    }
}
