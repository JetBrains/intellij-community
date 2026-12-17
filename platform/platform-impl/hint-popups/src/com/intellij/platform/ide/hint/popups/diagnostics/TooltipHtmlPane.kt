// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.ide.IdeTooltipManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.compose.swing.widthBasedLayout
import com.intellij.ui.HintHint
import com.intellij.ui.JBColor
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.ui.Html
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.components.text.EditorPaneKind
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.focusRequester
import org.jetbrains.compose.swing.modifier.interaction.initialFocus
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.styleable
import java.awt.Color
import java.awt.Insets
import javax.swing.border.Border
import javax.swing.event.HyperlinkEvent
import javax.swing.text.AbstractDocument
import javax.swing.text.View

private val TooltipPaneConfiguration: JBHtmlPaneConfiguration = IdeTooltipManager.tooltipPaneConfiguration(breakLinesAtPunctuation = true)

@Stable
internal class TooltipStyle(private val hintHint: HintHint) {
  val textBackground: Color = hintHint.textBackground
  val paneBackground: Color? = textBackground.takeIf { hintHint.isOpaqueAllowed }
  val paneForeground: Color? = JBColor.foreground().takeIf { hintHint.isOwnBorderAllowed }
  val paneBorder: Border? = if (hintHint.isOwnBorderAllowed) IdeTooltipManager.createTooltipBorder() else null

  @Suppress("HardCodedStringLiteral")
  fun prepareHtml(html: @NlsContexts.Tooltip String): @NlsContexts.Tooltip String =
    IdeTooltipManager.prepareTooltipHtml(Html(html).setKeepFont(true), hintHint).replaceFirst("</head>", "${descriptionStyle()}</head>")
}

internal fun infoTooltipStyle(): TooltipStyle = TooltipStyle(HintHint().setAwtTooltip(true).setStatus(HintHint.Status.Info))

@Composable
@OptIn(SwingComponentLibraryApi::class)
context(scope: ConstrainedScope)
internal fun TooltipHtmlPane(
  html: @NlsContexts.Tooltip String,
  style: TooltipStyle,
  onLink: (TooltipLink) -> Unit,
  modifier: SwingModifier = SwingModifier,
  requestFocus: Boolean = false,
  focusRequester: FocusRequester? = null,
) {
  val preparedHtml = remember(html, style) { style.prepareHtml(html) }

  SwingNode(
    factory = ::TooltipPane,
    modifier = modifier
      .widthBasedLayout()
      .clientProperty(UIUtil.TEXT_COPY_ROOT, true)
      .hyperlinkListener { event ->
        if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) {
          onLink(TooltipLink(event.description, event.url, event.inputEvent))
        }
      }
      .then(if (focusRequester != null) SwingModifier.focusRequester(focusRequester) else SwingModifier)
      .then(if (requestFocus) SwingModifier.initialFocus() else SwingModifier)
      .styleable(EditorPaneKind) {
        border(style.paneBorder)
        style.paneForeground?.let { foreground(it) }
        opaque(style.paneBackground != null)
        background(style.textBackground)
      },
    update = {
      set(preparedHtml) { text = it }
    },
    onRelease = { Disposer.dispose(this) },
  )
}

private class TooltipPane : JBHtmlPane(JBHtmlPaneStyleConfiguration(), TooltipPaneConfiguration), WidthBasedLayout {
  override fun getPreferredWidth(): Int = readRootView(Int.MAX_VALUE) { rootView, insets ->
    spanWithInsets(rootView.getPreferredSpan(View.X_AXIS), insets.left + insets.right)
  }

  override fun getPreferredHeight(width: Int): Int = readRootView(if (width == Int.MAX_VALUE) preferredWidth else width) { rootView, insets ->
    spanWithInsets(rootView.getPreferredSpan(View.Y_AXIS), insets.top + insets.bottom)
  }

  private inline fun readRootView(width: Int, read: (rootView: View, insets: Insets) -> Int): Int {
    val document = document as? AbstractDocument
    document?.readLock()
    try {
      val insets = insets
      val rootView = getUI().getRootView(this)
      if (width == Int.MAX_VALUE) {
        rootView.setSize(Int.MAX_VALUE.toFloat(), Int.MAX_VALUE.toFloat())
      }
      else {
        rootView.setSize((width - insets.left - insets.right).coerceAtLeast(1).toFloat(), (Short.MAX_VALUE - insets.top - insets.bottom).toFloat())
      }
      return read(rootView, insets)
    }
    finally {
      document?.readUnlock()
    }
  }
}

private fun spanWithInsets(span: Float, insets: Int): Int = minOf(span.toLong() + insets, Int.MAX_VALUE.toLong()).toInt()

private fun descriptionStyle(): String {
  val description = "div.${LineTooltipRenderer.DESCRIPTION_CLASS}"
  val fontSize = JBUI.Fonts.label(PopupLayoutConstraints.FONT_SIZE).size
  val sectionGap = JBUI.scale(PopupLayoutConstraints.SECTION_GAP)
  val paragraphGap = JBUI.scale(PopupLayoutConstraints.PARAGRAPH_GAP)
  val lineHeight = JBUI.scale(PopupLayoutConstraints.LINE_HEIGHT)
  return """
    <style>
    $description { margin-top: ${sectionGap}pt; }
    $description p, $description p-implied { font-size: ${fontSize}pt; line-height: ${lineHeight}px; }
    $description p { margin: 0; padding: ${paragraphGap}pt 0 0 0; }
    $description ul, $description ol { padding: ${paragraphGap}pt 0 0 0; }
    $description li, $description li p, $description li p-implied { padding: 0; }
    $description li p, $description li p-implied { line-height: ${lineHeight}px; }
    $description p.${LineTooltipRenderer.DESCRIPTION_TITLE_CLASS} { padding: 0 0 ${paragraphGap}pt 0; }
    $description code { padding-top: 0; padding-bottom: 0; margin: 0; }
    </style>
  """.trimIndent()
}
