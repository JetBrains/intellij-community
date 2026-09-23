// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.hover

import androidx.compose.runtime.Composable
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.ui.DocumentationPopupModel
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.HoverPopupComponentFactory
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.platform.ide.hint.popups.VerticalSplitMeasurePolicy
import com.intellij.platform.ide.hint.popups.diagnostics.DiagnosticsPopup
import com.intellij.platform.ide.hint.popups.diagnostics.HoverDiagnostic
import com.intellij.platform.ide.hint.popups.diagnostics.HoverDiagnostics
import com.intellij.platform.ide.hint.popups.documentation.DocumentationPopup
import com.intellij.platform.ide.hint.popups.documentation.DocumentationPopupModelImpl
import com.intellij.util.ui.JBUI
import org.jetbrains.compose.swing.foundation.layout.Layout
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import javax.swing.JComponent

internal class HoverPopupComponentFactoryImpl : HoverPopupComponentFactory {
  override fun createComponent(
    parentDisposable: Disposable,
    editor: Editor,
    diagnostics: List<LineTooltipRenderer>,
    documentation: DocumentationPopupModel?,
    requestFocus: Boolean,
    onDismiss: Runnable,
  ): JComponent? {
    val hoverDiagnostics = diagnostics.mapNotNull { renderer ->
      renderer.getContent(editor, false)?.let { HoverDiagnostic(renderer, it) }
    }
    if (hoverDiagnostics.isEmpty() && documentation == null) return null
    val documentationModel = documentation as DocumentationPopupModelImpl?

    return composeSwingPopupContent(parentDisposable, documentation?.parameters?.dataProvider) {
      HoverPopup(
        diagnostics = HoverDiagnostics(hoverDiagnostics),
        documentation = documentationModel,
        editor = editor,
        requestFocus = requestFocus,
        onDismiss = onDismiss::run,
      )
    }
  }
}

@Composable
private fun HoverPopup(
  diagnostics: HoverDiagnostics,
  documentation: DocumentationPopupModelImpl?,
  editor: Editor,
  requestFocus: Boolean,
  onDismiss: () -> Unit,
  modifier: SwingModifier = SwingModifier,
) {
  Layout(measurePolicy = HoverPopupMeasurePolicy, modifier = modifier) {
    val width = SwingModifier.widthIn(
      min = JBUI.scale(PopupLayoutConstraints.MIN_WIDTH),
      max = JBUI.scale(PopupLayoutConstraints.MAX_WIDTH),
    )

    if (diagnostics.items.isNotEmpty()) {
      DiagnosticsPopup(
        diagnostics = diagnostics,
        editor = editor,
        requestFocus = requestFocus,
        onDismiss = onDismiss,
        modifier = width,
      )
    }

    if (documentation != null) {
      DocumentationPopup(documentation, width)
    }
  }
}

private val HoverPopupMeasurePolicy = VerticalSplitMeasurePolicy(::splitDiagnosticsAndDocumentation)

private fun splitDiagnosticsAndDocumentation(heights: List<Int>, available: Int): List<Int> {
  if (heights.size < 2) return heights.map { available }

  val [diagnostics, documentation] = heights
  val diagnosticsHeight = when {
    diagnostics + documentation <= available || diagnostics < available / 2 -> diagnostics
    documentation < available / 2 -> available - documentation
    else -> (diagnostics.toDouble() / (diagnostics + documentation) * available).toInt()
  }.coerceIn(0, available)

  return listOf(diagnosticsHeight, available - diagnosticsHeight)
}
