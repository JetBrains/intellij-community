// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.hover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.PopupContent
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.HoverPopupComponentFactory
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.platform.ide.hint.popups.VerticalSplitMeasurePolicy
import com.intellij.platform.ide.hint.popups.diagnostics.DiagnosticsPopup
import com.intellij.platform.ide.hint.popups.diagnostics.HoverDiagnostic
import com.intellij.platform.ide.hint.popups.diagnostics.HoverDiagnostics
import com.intellij.platform.ide.hint.popups.documentation.AttachablePopupContent
import com.intellij.platform.ide.hint.popups.documentation.DocumentationPopup
import com.intellij.platform.ide.hint.popups.documentation.documentationPopupDataProvider
import com.intellij.ui.AppUIUtil
import com.intellij.ui.popup.AbstractPopup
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
    documentation: DocumentationBrowser?,
    jointHover: Boolean,
    requestFocus: Boolean,
    onDismiss: Runnable,
    onOpenInToolWindow: Runnable,
  ): PopupContent? {
    val diagnosticItems = diagnostics.mapNotNull { renderer ->
      renderer.getContent(editor, false)?.let { HoverDiagnostic(renderer, it) }
    }
    if (diagnosticItems.isEmpty() && documentation == null) return null
    val hoverDiagnostics = HoverDiagnostics(diagnosticItems)

    val popup = mutableStateOf<AbstractPopup?>(null)
    lateinit var root: JComponent
    val dataProvider = documentation?.let { documentationPopupDataProvider(it, popup) { root } }
    root = composeSwingPopupContent(parentDisposable, dataProvider) {
      HoverPopup(
        diagnostics = hoverDiagnostics,
        editor = editor,
        requestFocus = requestFocus,
        onDismiss = onDismiss::run,
        modifier = SwingModifier.widthIn(
          min = JBUI.scale(PopupLayoutConstraints.MIN_WIDTH),
          max = JBUI.scale(PopupLayoutConstraints.MAX_WIDTH),
        ),
        content = documentation?.let { browser ->
          {
            DocumentationPopup(
              project = browser.project,
              browser = browser,
              jointHover = jointHover,
              popup = popup.value,
              onOpenInToolWindow = onOpenInToolWindow::run,
            )
          }
        },
      )
    }
    AppUIUtil.targetToDevice(root, editor.component.rootPane?.layeredPane)
    return AttachablePopupContent(root, popup)
  }
}

@Composable
private fun HoverPopup(
  diagnostics: HoverDiagnostics,
  editor: Editor,
  requestFocus: Boolean,
  onDismiss: () -> Unit,
  modifier: SwingModifier = SwingModifier,
  content: (@Composable () -> Unit)? = null,
) {
  Layout(measurePolicy = HoverPopupMeasurePolicy, modifier = modifier) {
    if (diagnostics.items.isNotEmpty()) {
      DiagnosticsPopup(
        diagnostics = diagnostics,
        editor = editor,
        requestFocus = requestFocus,
        onDismiss = onDismiss,
      )
    }

    content?.invoke()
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
