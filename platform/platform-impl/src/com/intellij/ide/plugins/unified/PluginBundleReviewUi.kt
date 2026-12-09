// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.newui.PluginLogo
import com.intellij.ui.ClickListener
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.InlineBanner
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.gridLayout.UnscaledGapsY
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.Nls
import java.awt.Dimension
import java.awt.event.MouseEvent
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

internal val bundleReviewRowSpacing = object : IntelliJSpacingConfiguration() {
  override val verticalComponentGap: Int = 2
}

internal fun Panel.bundleReviewPluginRow(
  descriptor: IdeaPluginDescriptor,
  name: JBLabel,
  details: JBLabel,
  trailing: JComponent?,
  configureCheckbox: (JCheckBox.() -> Unit)? = null,
) {
  row {
    val checkbox = if (configureCheckbox == null) {
      cell()
      null
    }
    else {
      checkBox("").gap(RightGap.SMALL).applyToComponent {
        text = null
        configureCheckbox()
      }.component
    }
    icon(IconUtil.resizeSquared(PluginLogo.getIcon(descriptor, false, false, false), 32)).gap(RightGap.SMALL)
    panel {
      customizeSpacingConfiguration(bundleReviewRowSpacing) {
        row {
          cell(name).bold().applyToComponent {
            putClientProperty("html.disable", true)
            if (checkbox != null) {
              labelFor = checkbox
              object : ClickListener() {
                override fun onClick(event: MouseEvent, clickCount: Int): Boolean {
                  if (!checkbox.isEnabled || !SwingUtilities.isLeftMouseButton(event)) return false
                  checkbox.requestFocusInWindow()
                  checkbox.doClick(0)
                  return true
                }
              }.installOn(this)
            }
          }
        }
        row { cell(details) }
      }
    }.resizableColumn().align(AlignX.FILL)
    if (trailing != null) cell(trailing).align(AlignX.RIGHT)
  }.layout(RowLayout.PARENT_GRID).customize(UnscaledGapsY(top = 4, bottom = 4))
}

internal fun bundleReviewSecondaryLabel(@Nls text: String): JBLabel = JBLabel(text).apply {
  putClientProperty("html.disable", true)
  font = JBFont.small().asPlain()
  foreground = UIUtil.getContextHelpForeground()
  isVisible = text.isNotEmpty()
}

internal fun bundleReviewPluginDetails(@Nls vendor: String?, @Nls version: String?): @Nls String =
  listOfNotNull(vendor?.takeIf(String::isNotBlank), version?.takeIf(String::isNotBlank)).joinToString(" · ")

internal fun bundleReviewBanner(@Nls message: String, warning: Boolean): InlineBanner =
  InlineBanner(message, if (warning) EditorNotificationPanel.Status.Warning else EditorNotificationPanel.Status.Info).showCloseButton(false)

internal fun bundleReviewScrollPane(content: JComponent): JBScrollPane = JBScrollPane(content).apply {
  border = JBUI.Borders.empty()
  viewportBorder = null
  isOpaque = false
  viewport.isOpaque = false
  horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
}

internal fun JBScrollPane.fitBundleReviewList() {
  preferredSize = Dimension(
    preferredSize.width.coerceIn(JBUI.scale(440), JBUI.scale(560)),
    preferredSize.height.coerceAtMost(JBUI.scale(360)),
  )
}
