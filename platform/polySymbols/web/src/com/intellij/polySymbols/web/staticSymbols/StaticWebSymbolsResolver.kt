// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.web.staticSymbols

import com.intellij.polySymbols.PolySymbol
import com.intellij.polySymbols.PolySymbolKind
import com.intellij.polySymbols.PolySymbolModifier
import com.intellij.polySymbols.completion.PolySymbolCodeCompletionItem
import com.intellij.polySymbols.impl.canUnwrapSymbols
import com.intellij.polySymbols.patterns.GroupPatternBuilder
import com.intellij.polySymbols.patterns.PolySymbolPatternSymbolsResolver
import com.intellij.polySymbols.query.PolySymbolMatch
import com.intellij.polySymbols.query.PolySymbolNameConversionRules
import com.intellij.polySymbols.query.PolySymbolQueryExecutor
import com.intellij.polySymbols.query.PolySymbolQueryStack

/**
 * Resolves the symbols of a pattern of a static web symbol, as the `items` of a web-types pattern do.
 *
 * A query of each kind excludes the abstract symbols, and it can also exclude the virtual symbols.
 * A match of one name segment unwraps to the symbols of the segment only if all of them have the name of the match.
 * So a symbol that a pattern matches with another name, such as `pressup` for `press`, keeps its matched name.
 */
class StaticWebSymbolsResolver private constructor(
  private val references: List<Reference>,
) : PolySymbolPatternSymbolsResolver {

  private val kinds: Set<PolySymbolKind> = references.mapTo(LinkedHashSet()) { it.kind }

  override fun getSymbolKinds(context: PolySymbol?): Set<PolySymbolKind> =
    kinds

  override fun codeCompletion(
    name: String,
    position: Int,
    stack: PolySymbolQueryStack,
    queryExecutor: PolySymbolQueryExecutor,
  ): List<PolySymbolCodeCompletionItem> =
    references.flatMap { reference ->
      reference.executor(queryExecutor).codeCompletionQuery(reference.kind, name, position) {
        reference.configure(this, stack)
      }
    }

  override fun listSymbols(
    stack: PolySymbolQueryStack,
    queryExecutor: PolySymbolQueryExecutor,
    expandPatterns: Boolean,
  ): List<PolySymbol> =
    references.flatMap { reference ->
      reference.executor(queryExecutor).listSymbolsQuery(reference.kind, expandPatterns) {
        reference.configure(this, stack)
      }.unwrapMatches()
    }

  override fun matchName(name: String, stack: PolySymbolQueryStack, queryExecutor: PolySymbolQueryExecutor): List<PolySymbol> =
    references.flatMap { reference ->
      reference.executor(queryExecutor).nameMatchQuery(reference.kind, name) {
        reference.configure(this, stack)
      }.unwrapMatches()
    }

  private fun List<PolySymbol>.unwrapMatches(): List<PolySymbol> =
    flatMap { symbol ->
      if (symbol is PolySymbolMatch
          && symbol.nameSegments.size == 1
          && symbol.nameSegments[0].let { segment -> segment.canUnwrapSymbols() && segment.symbols.all { it.name == symbol.name } })
        symbol.nameSegments[0].symbols
      else
        listOf(symbol)
    }

  /**
   * A kind of the symbols that the pattern resolves.
   * The query excludes the virtual symbols if [includeVirtual] is false, and it uses the [nameConversionRules].
   */
  class Reference(
    val kind: PolySymbolKind,
    val includeVirtual: Boolean = true,
    val nameConversionRules: List<PolySymbolNameConversionRules> = emptyList(),
  ) {
    internal fun executor(queryExecutor: PolySymbolQueryExecutor): PolySymbolQueryExecutor =
      if (nameConversionRules.isEmpty()) queryExecutor else queryExecutor.withNameConversionRules(nameConversionRules)

    internal fun configure(builder: PolySymbolQueryExecutor.QueryBuilder<*>, stack: PolySymbolQueryStack) {
      if (!includeVirtual) builder.exclude(PolySymbolModifier.VIRTUAL)
      builder.exclude(PolySymbolModifier.ABSTRACT)
      builder.additionalScope(stack)
    }
  }

  companion object {
    /** Gives a resolver of the [kinds], with the virtual symbols and no name conversion rules. */
    fun of(vararg kinds: PolySymbolKind): StaticWebSymbolsResolver =
      StaticWebSymbolsResolver(kinds.map { Reference(it) })

    /** Gives a resolver of the [references]. */
    fun of(vararg references: Reference): StaticWebSymbolsResolver =
      StaticWebSymbolsResolver(references.toList())
  }
}

/** Resolves the symbols of the [kinds] in this group, as the `items` of a web-types pattern do. */
fun GroupPatternBuilder.items(vararg kinds: PolySymbolKind) {
  symbolsResolver(StaticWebSymbolsResolver.of(*kinds))
}

/**
 * Resolves the symbols of the [references] in this group, as the `items` of a web-types pattern do.
 * A reference can exclude the virtual symbols or give the name conversion rules of its kind.
 */
fun GroupPatternBuilder.items(vararg references: StaticWebSymbolsResolver.Reference) {
  symbolsResolver(StaticWebSymbolsResolver.of(*references))
}
