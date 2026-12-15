// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.testFramework.query

import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.polySymbols.PolySymbol
import com.intellij.polySymbols.PolySymbolKind
import com.intellij.polySymbols.PolySymbolQualifiedName
import com.intellij.polySymbols.completion.PolySymbolCodeCompletionItem
import com.intellij.polySymbols.query.PolySymbolListSymbolsQueryParams
import com.intellij.polySymbols.query.PolySymbolQueryExecutor
import com.intellij.polySymbols.query.PolySymbolQueryStack
import com.intellij.polySymbols.query.PolySymbolScope
import com.intellij.polySymbols.testFramework.DebugOutputPrinter
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.UsefulTestCase
import java.io.File
import java.util.function.Function

fun UsefulTestCase.doTest(testPath: String, test: () -> String) {
  doTest(testPath, PlatformTestUtil.getTestName(name, true), test)
}

/**
 * Compares the result of [test] with the `<testName>.gold.txt` file in [testPath].
 * Creates an empty gold file when it does not exist.
 */
fun doTest(testPath: String, testName: String, test: () -> String) {
  val result = test().replace("\r\n", "\n").trim()
  val expectedFile = File(testPath, "$testName.gold.txt")
  if (!expectedFile.exists()) {
    expectedFile.createNewFile()
  }
  val expected = FileUtil.loadFile(expectedFile)
    .replace("\r\n", "\n")
    .trim()
  if (result != expected) {
    throw FileComparisonFailedError(testName, expected, result, expectedFile.toString())
  }
}

fun printCodeCompletionItems(items: List<PolySymbolCodeCompletionItem>,
                             printer: DebugOutputPrinter = PolySymbolsDebugOutputPrinter()): String =
  printer.printValue(
    items.sortedWith(Comparator
                       .comparing<PolySymbolCodeCompletionItem, PolySymbol.Priority> {
                         it.priority ?: PolySymbol.Priority.NORMAL
                       }
                       .thenComparing(Function { it.name })
                       .thenComparing(Function { it.offset })))

fun printMatches(matches: List<PolySymbol>, printer: DebugOutputPrinter = PolySymbolsDebugOutputPrinter()): String =
  printer.printValue(
    matches.sortedWith(
      compareBy<PolySymbol> { it.priority ?: PolySymbol.Priority.NORMAL }
        .thenBy { it.name }
    )
  )

/**
 * Prints the symbols of the [kinds] that list queries of the [queryExecutor] give, if the [filter] accepts them, sorted by name.
 * Then it prints the symbols of the [nestedKinds] that each symbol holds as a scope, up to the [maxDepth] level.
 * A golden test of a move of static symbols, such as from a web-types file to Kotlin, compares the result before and after the move.
 */
fun printSymbolTree(
  queryExecutor: PolySymbolQueryExecutor,
  kinds: List<PolySymbolKind>,
  nestedKinds: List<PolySymbolKind> = emptyList(),
  maxDepth: Int = 2,
  filter: (PolySymbol) -> Boolean = { true },
  printer: DebugOutputPrinter = PolySymbolsDebugOutputPrinter(),
): String {
  val result = StringBuilder()
  val params = PolySymbolListSymbolsQueryParams.create(queryExecutor, expandPatterns = false)
  fun printSymbols(path: List<PolySymbolQualifiedName>, kind: PolySymbolKind, symbols: List<PolySymbol>, depth: Int) {
    for (symbol in symbols.sortedBy { it.name }) {
      val symbolPath = path + kind.withName(symbol.name)
      result.append("== ").append(symbolPath.joinToString("/")).append('\n')
        .append(printer.printValue(symbol)).append('\n')
      if (depth < maxDepth && symbol is PolySymbolScope) {
        for (nestedKind in nestedKinds) {
          printSymbols(symbolPath, nestedKind, symbol.getSymbols(nestedKind, params, PolySymbolQueryStack(symbol)), depth + 1)
        }
      }
    }
  }
  for (kind in kinds) {
    printSymbols(emptyList(), kind, queryExecutor.listSymbolsQuery(kind, false).run().filter(filter), 1)
  }
  return result.toString()
}
