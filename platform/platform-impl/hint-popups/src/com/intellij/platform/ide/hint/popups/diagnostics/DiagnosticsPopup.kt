// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.openapi.editor.Editor
import com.intellij.platform.compose.swing.components.PageSwitcher
import com.intellij.platform.ide.hint.popups.HorizontalSeparator
import com.intellij.platform.ide.hint.popups.VerticalSplitMeasurePolicy
import com.intellij.util.ui.JBUI
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.Layout
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.keyboard.onKeyStroke
import javax.swing.JComponent

@Immutable
internal data class HoverDiagnostics(val items: List<HoverDiagnostic>)

@Composable
internal fun DiagnosticsPopup(
  diagnostics: HoverDiagnostics,
  editor: Editor,
  requestFocus: Boolean,
  onDismiss: () -> Unit,
  modifier: SwingModifier = SwingModifier,
) {
  val items = diagnostics.items
  var pageIndex by remember(diagnostics) { mutableIntStateOf(0) }
  var expandedIndex by remember(diagnostics) { mutableStateOf<Int?>(null) }

  val style = remember { infoTooltipStyle() }
  val paged = items.size > 2

  Layout(
    measurePolicy = DiagnosticsMeasurePolicy,
    modifier = modifier.background(style.textBackground, RectangleShape),
  ) {
    if (paged) {
      val selectPage = { index: Int -> pageIndex = index; expandedIndex = null }

      Column(
        SwingModifier
          .onKeyStroke("LEFT", JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) {
            selectPage((pageIndex + items.size - 1) % items.size)
          }
          .onKeyStroke("RIGHT", JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) {
            selectPage((pageIndex + 1) % items.size)
          },
      ) {
        PageSwitcher(
          pageIndex = pageIndex,
          pageCount = items.size,
          onPageChange = selectPage,
          modifier = SwingModifier.padding(
            start = JBUI.scale(PopupLayoutConstraints.PAGE_SWITCHER_START_INSET),
            top = JBUI.scale(PopupLayoutConstraints.COMPACT_PADDING),
            end = JBUI.scale(PopupLayoutConstraints.TOOLBAR_EDGE_INSET),
          ),
        )

        key(pageIndex) {
          DiagnosticTooltip(
            diagnostic = items[pageIndex],
            expanded = expandedIndex == pageIndex,
            editor = editor,
            style = style,
            onExpandedChange = { expandedIndex = if (it) pageIndex else null },
            onDismiss = onDismiss,
            modifier = SwingModifier.fillMaxWidth(),
            compact = true,
            requestFocus = requestFocus,
          )
        }
      }
    }
    else {
      for ([index, diagnostic] in items.withIndex()) {
        key(diagnostic) {
          Column {
            if (index > 0) {
              HorizontalSeparator()
            }

            DiagnosticTooltip(
              diagnostic = diagnostic,
              expanded = expandedIndex == index,
              editor = editor,
              style = style,
              onExpandedChange = { expandedIndex = if (it) index else null },
              onDismiss = onDismiss,
              modifier = SwingModifier.fillMaxWidth(),
              shortcutsEnabled = index == (expandedIndex ?: 0),
              requestFocus = requestFocus && index == 0,
            )
          }
        }
      }
    }
  }
}

private val DiagnosticsMeasurePolicy = VerticalSplitMeasurePolicy(splitHeight = ::splitInProportion)

private fun splitInProportion(heights: List<Int>, available: Int): List<Int> {
  val total = heights.sum()
  if (total <= available) return heights.toMutableList().also { if (it.isNotEmpty()) it[it.lastIndex] += available - total }
  if (total == 0) return heights.map { 0 }

  var remaining = available
  return heights.mapIndexed { index, height ->
    val share = if (index == heights.lastIndex) remaining else (available.toLong() * height / total).toInt().coerceIn(0, remaining)
    remaining -= share
    share
  }
}
