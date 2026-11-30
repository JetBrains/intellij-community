// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.backend.providers.calculator

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.searcheverywhere.EvaluationResult
import com.intellij.ide.actions.searcheverywhere.evaluate
import com.intellij.lang.LangBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.platform.searchEverywhere.presentations.SeBasicItemPresentationBuilder
import com.intellij.platform.searchEverywhere.presentations.SeItemPresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

/**
 * The [result] of the expression that the user typed. The selection copies its value to the clipboard.
 */
@ApiStatus.Internal
class SeCalculatorItem(val result: EvaluationResult) : SeItem {
  override val rawObject: Any get() = result
  override fun weight(): Int = WEIGHT

  override suspend fun presentation(): SeItemPresentation {
    val shortcutText = KeymapUtil.getKeystrokeText(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
    return SeBasicItemPresentationBuilder()
      .withIcon(AllIcons.Debugger.EvaluateExpression)
      .withText(LangBundle.message("search.everywhere.calculator.result.0", result.value))
      .withDescription(LangBundle.message("search.everywhere.calculator.shortcut.0", shortcutText))
      .build()
  }

  companion object {
    /** The weight of the legacy contributor. The result list puts the calculator first anyway, see `SeResultList`. */
    const val WEIGHT: Int = 0x8000
  }
}

/**
 * Evaluates the query as an arithmetic expression, and copies the result to the clipboard on selection.
 *
 * A query that is a plain number gives no result. The evaluator is [evaluate].
 */
@ApiStatus.Internal
class SeCalculatorProvider : SeItemsProvider {
  override val id: String get() = SeProviderIdUtils.CALCULATOR_ID
  override val displayName: @Nls String get() = LangBundle.message("search.everywhere.calculator.group.name")

  override suspend fun collectItems(params: SeParams, collector: SeItemsProvider.Collector) {
    val expression = params.inputQuery
    val value = evaluateOrNull(expression) ?: return
    collector.put(SeCalculatorItem(EvaluationResult(value, expression)))
  }

  override suspend fun itemSelected(item: SeItem, modifiers: Int, searchText: String): Boolean {
    val calculatorItem = item as? SeCalculatorItem ?: return false
    withContext(Dispatchers.EDT) {
      CopyPasteManager.getInstance().setContents(StringSelection(calculatorItem.result.value))
    }
    return true
  }

  override suspend fun canBeShownInFindResults(): Boolean = false

  override fun dispose() {}

  companion object {
    /**
     * The value of [expression], or null when [expression] is a plain number or no expression.
     */
    fun evaluateOrNull(expression: String): String? {
      if (expression.toDoubleOrNull() != null) return null
      return try {
        evaluate(expression)
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        null
      }
    }
  }
}
