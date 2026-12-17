// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.ide.documentation.DOCUMENTATION_BROWSER
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.SwingTextTrimmer
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.icon
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.heightIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.style.toolTip
import javax.swing.Icon
import javax.swing.JComponent

@ApiStatus.Internal
fun documentationDataProvider(
  browser: DocumentationBrowser,
  root: () -> JComponent,
): UiDataProvider = UiDataProvider { sink ->
  sink[DOCUMENTATION_BROWSER] = browser
  UIUtil.findComponentOfType(root(), ConstrainableDocumentationPane::class.java)?.let { sink.uiDataSnapshot(it) }
}

@Composable
@ApiStatus.Internal
fun ConstrainedScope.DocumentationLocationLabel(
  locationText: @NlsContexts.Label String?,
  icon: Icon?,
  modifier: SwingModifier = SwingModifier,
) {
  val text: @NlsSafe String = locationText.orEmpty()
  val trimmer = remember { SwingTextTrimmer.createCenterTrimmer(0.8f) }
  val lineHeight = GraphicsUtil.fontMetrics(JBFont.label()).height

  Label(
    text,
    modifier = modifier
      .heightIn(min = lineHeight)
      .clientProperty(SwingTextTrimmer.KEY, trimmer),
    style = {
      icon(icon)
      iconTextGap(JBUI.scale(PopupLayoutConstraints.ITEM_GAP))
      toolTip { text.takeIf { trimmer.isTrimmed } }
    },
  )
}
