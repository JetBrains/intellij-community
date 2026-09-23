// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.openapi.util.Disposer
import com.intellij.platform.compose.swing.components.style.EditorPaneKind
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.foundation.layout.Arrangement
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.tooling.Preview
import javax.swing.event.HyperlinkEvent

private val DefaultHtmlPaneStyleConfiguration = JBHtmlPaneStyleConfiguration()
private val DefaultHtmlPaneConfiguration = JBHtmlPaneConfiguration()

/**
 * Renders HTML with [JBHtmlPane].
 *
 * The pane wraps its text at the width that its container gives it.
 * Attach [hyperlinkListener] to [modifier] to handle link events.
 * Remember custom [styleConfiguration] and [paneConfiguration] instances because changing either recreates the pane.
 *
 * @param html the HTML markup to render
 * @param modifier the [SwingModifier] for the HTML pane
 * @param style the [SwingStyle] for the HTML pane
 * @param styleConfiguration the CSS style configuration for [JBHtmlPane]
 * @param paneConfiguration the pane configuration for [JBHtmlPane]
 * @see com.intellij.ui.components.JBHtmlPane
 */
@Composable
@ApiStatus.Experimental
public fun HtmlPane(
  html: @Nls String,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<TextStyleScope> = SwingStyle,
  styleConfiguration: JBHtmlPaneStyleConfiguration = DefaultHtmlPaneStyleConfiguration,
  paneConfiguration: JBHtmlPaneConfiguration = DefaultHtmlPaneConfiguration,
) {
  key(styleConfiguration, paneConfiguration) {
    SwingNode(
      factory = { JBHtmlPane(styleConfiguration, paneConfiguration) },
      modifier = modifier.styleable(EditorPaneKind, style),
      update = {
        set(html) { this.text = it }
      },
      onRelease = { Disposer.dispose(this) },
    )
  }
}

@Preview
@Composable
@Suppress("HardCodedStringLiteral", "unused")
private fun HtmlPanePreview() {
  var lastLink by remember { mutableStateOf("none") }

  Column(verticalArrangement = Arrangement.spacedBy(JBUI.scale(8))) {
    HtmlPane(
      html = "<html><body>Use <code>HtmlPane</code> to render <a href=\"sample\">HTML links</a>.</body></html>",
      modifier = SwingModifier.hyperlinkListener { event ->
        if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) lastLink = event.description
      },
      style = { opaque(false) },
    )
    Label("Last link: $lastLink")
  }
}
