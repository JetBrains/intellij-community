// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diff.impl.settings

import com.intellij.application.options.colors.ColorAndFontDescription
import com.intellij.application.options.colors.ColorAndFontOptions
import com.intellij.application.options.colors.OptionsPanelImpl
import com.intellij.diff.util.TextDiffTypeFactory
import com.intellij.openapi.application.ApplicationBundle
import com.intellij.openapi.diff.DiffBundle
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorSchemeAttributeDescriptor
import com.intellij.ui.ColorPanel
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.EventDispatcher
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import javax.swing.JComponent
import javax.swing.JPanel

internal class DiffColorDescriptionPanel(private val options: ColorAndFontOptions) : JPanel(BorderLayout()),
                                                                                     OptionsPanelImpl.ColorDescriptionPanel {
  private val dispatcher = EventDispatcher.create(OptionsPanelImpl.ColorDescriptionPanel.Listener::class.java)

  private lateinit var backgroundColorPanel: ColorPanel
  private lateinit var ignoredColorPanel: ColorPanel
  private lateinit var stripeMarkColorPanel: ColorPanel
  private lateinit var inheritIgnoredCheckBox: JBCheckBox

  init {
    val panel = panel {
      row(DiffBundle.message("merge.color.options.background.color.label")) {
        backgroundColorPanel = cell(ColorPanel()).component
      }
      row(DiffBundle.message("merge.color.options.ignored.color.label")) {
        ignoredColorPanel = cell(ColorPanel()).component
      }
      row(ApplicationBundle.message("checkbox.color.error.stripe.mark")) {
        stripeMarkColorPanel = cell(ColorPanel()).component
      }
      row {
        inheritIgnoredCheckBox = checkBox(DiffBundle.message("option.inherit.ignored.color")).component
      }
    }
    panel.border = JBUI.Borders.empty(0, 10, 10, 10)
    add(panel, BorderLayout.CENTER)

    backgroundColorPanel.addActionListener(::onSettingsChanged)
    ignoredColorPanel.addActionListener(::onSettingsChanged)
    stripeMarkColorPanel.addActionListener(::onSettingsChanged)

    inheritIgnoredCheckBox.addActionListener { e ->
      ignoredColorPanel.isEnabled = !inheritIgnoredCheckBox.isSelected

      if (inheritIgnoredCheckBox.isSelected) {
        ignoredColorPanel.selectedColor = null
      }
      else {
        val background = backgroundColorPanel.selectedColor ?: JBColor.WHITE
        val gutterBackground = options.selectedScheme.defaultBackground
        ignoredColorPanel.selectedColor = TextDiffTypeFactory.getMiddleColor(background, gutterBackground)
      }

      onSettingsChanged(e)
    }
  }

  override fun getPanel(): JComponent = this

  private fun onSettingsChanged(e: ActionEvent) {
    dispatcher.multicaster.onSettingsChanged(e)
  }

  override fun resetDefault() {
    backgroundColorPanel.isEnabled = false
    ignoredColorPanel.isEnabled = false
    stripeMarkColorPanel.isEnabled = false
    inheritIgnoredCheckBox.isEnabled = false
    inheritIgnoredCheckBox.isSelected = false
  }

  override fun reset(description: EditorSchemeAttributeDescriptor) {
    if (description !is ColorAndFontDescription) return

    val ignoredColor = description.foregroundColor
    val inheritIgnored = ignoredColor == null

    backgroundColorPanel.isEnabled = true
    ignoredColorPanel.isEnabled = !inheritIgnored
    stripeMarkColorPanel.isEnabled = true
    inheritIgnoredCheckBox.isEnabled = true

    backgroundColorPanel.selectedColor = description.backgroundColor
    ignoredColorPanel.selectedColor = ignoredColor
    stripeMarkColorPanel.selectedColor = description.errorStripeColor
    inheritIgnoredCheckBox.isSelected = inheritIgnored
  }

  override fun apply(descriptor: EditorSchemeAttributeDescriptor, scheme: EditorColorsScheme?) {
    if (descriptor !is ColorAndFontDescription) return

    descriptor.isBackgroundChecked = true
    descriptor.isForegroundChecked = true
    descriptor.isErrorStripeChecked = true

    descriptor.backgroundColor = backgroundColorPanel.selectedColor
    descriptor.foregroundColor = if (inheritIgnoredCheckBox.isSelected) null else ignoredColorPanel.selectedColor
    descriptor.errorStripeColor = stripeMarkColorPanel.selectedColor

    descriptor.apply(scheme)
  }

  override fun addListener(listener: OptionsPanelImpl.ColorDescriptionPanel.Listener) {
    dispatcher.addListener(listener)
  }
}
