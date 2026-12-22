// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.tools.util.base

import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.tools.util.base.TextDiffViewerUtil.IgnorePolicySettingAction
import com.intellij.icons.AllIcons
import com.intellij.ide.HelpTooltip
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText
import com.intellij.openapi.diff.DiffBundle
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.Key
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.Nls
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Window
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.plaf.basic.BasicGraphicsUtils

/**
 * Shows [IgnorePolicyToolbarSelector] in the diff toolbar.
 * It updates the right toolbars of the open diffs at once, so the selector shows or hides without the delay of the scheduled update.
 */
internal class ShowIgnorePolicyInToolbarAction(private val settings: TextDiffSettings) :
  DumbAwareToggleAction(DiffBundle.message("option.ignore.policy.show.in.toolbar")) {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun isSelected(e: AnActionEvent): Boolean = settings.isShowIgnorePolicyInToolbar

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    settings.isShowIgnorePolicyInToolbar = state
    Window.getWindows().asSequence()
      .filter { it.isShowing }
      .flatMap { UIUtil.uiTraverser(it).filter(ActionToolbar::class.java) }
      .filter { it.place.endsWith(ActionPlaces.DIFF_RIGHT_TOOLBAR) }
      .forEach { it.updateActionsAsync() }
  }
}

/**
 * Selects the ignore policy of [settingAction] from the diff toolbar.
 * The button shows the "Ignore:" label and the short text of the policy.
 */
internal class IgnorePolicyToolbarSelector(
  private val settingAction: IgnorePolicySettingAction,
  private val settings: TextDiffSettings,
) : ActionGroup(), CustomComponentAction, DumbAware {
  init {
    templatePresentation.isPopupGroup = true
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val presentation = e.presentation
    presentation.isEnabledAndVisible = settings.isShowIgnorePolicyInToolbar && settingAction.availableOptions.size > 1
    if (!presentation.isVisible) return

    presentation.setValueText(settingAction.getShortText(settingAction.value))
  }

  override fun getChildren(e: AnActionEvent?): Array<AnAction> {
    return settingAction.availableOptions.map { IgnorePolicyOptionAction(settingAction, it) }.toTypedArray()
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
    return IgnorePolicyButton(this, settingAction, presentation, place)
  }
}

/**
 * Selects [option] from the popup of [IgnorePolicyToolbarSelector].
 * It is not [Toggleable], so the popup shows no checkmarks.
 */
private class IgnorePolicyOptionAction(
  private val settingAction: IgnorePolicySettingAction,
  val option: IgnorePolicy,
) : DumbAwareAction(settingAction.getText(option)) {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = settingAction.isOptionSelectionEnabled(e)
  }

  override fun actionPerformed(e: AnActionEvent) {
    settingAction.setValue(option)
  }
}

/**
 * Paints the "Ignore:" label in the inactive text color and the policy in the text color.
 * Opens a popup that highlights the current policy, and looks pressed while the popup is open.
 * Measures the text with the antialiasing and the fractional metrics of the painting, so the chevron follows the painted text.
 */
private class IgnorePolicyButton(
  private val selector: IgnorePolicyToolbarSelector,
  private val settingAction: IgnorePolicySettingAction,
  presentation: Presentation,
  place: String,
) : ActionButtonWithText(selector, presentation, place, ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE) {
  init {
    UISettings.setupComponentAntialiasing(this)
    UISettings.setupFractionalMetrics(this)
  }

  override fun actionPerformed(event: AnActionEvent) {
    HelpTooltip.hide(this)
    val value = settingAction.value
    val popup = JBPopupFactory.getInstance().createActionGroupPopup(
      null, selector, event.dataContext, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true, null, -1,
      { action -> action is IgnorePolicyOptionAction && action.option == value },
      ActionPlaces.getActionGroupPopupPlace(event.place))
    popup.addListener(object : JBPopupListener {
      override fun onClosed(event: LightweightWindowEvent) {
        Toggleable.setSelected(this@IgnorePolicyButton, null)
        ActionToolbar.findToolbarBy(this@IgnorePolicyButton)?.updateActionsAsync()
      }
    })
    Toggleable.setSelected(this, true)
    popup.showUnderneathOf(this)
  }

  override fun getDownArrowIcon(): Icon = AllIcons.General.ChevronDown

  override fun paintText(g: Graphics, fm: FontMetrics, text: String, textRect: Rectangle) {
    val valueRange = presentation.getClientProperty(VALUE_RANGE)
    if (!isEnabled || valueRange == null || text != presentation.text || valueRange.last >= text.length) {
      super.paintText(g, fm, text, textRect)
      return
    }

    g as Graphics2D
    val y = (textRect.y + fm.ascent).toFloat()
    var x = textRect.x.toFloat()
    listOf(0 until valueRange.first to inactiveTextColor,
           valueRange to foreground,
           valueRange.last + 1 until text.length to inactiveTextColor)
      .filterNot { (range, _) -> range.isEmpty() }
      .forEach { (range, color) ->
        val part = text.substring(range)
        g.color = color
        BasicGraphicsUtils.drawStringUnderlineCharAt(this, g, part, -1, x, y)
        x += fm.getStringBounds(part, g).width.toFloat()
      }
  }
}

/**
 * Sets the "Ignore: [value]" text, and keeps the position of [value] in it for [IgnorePolicyButton].
 */
private fun Presentation.setValueText(value: @Nls String) {
  val valueStart = DiffBundle.message("option.ignore.policy.toolbar.text", VALUE_MARKER).indexOf(VALUE_MARKER)
  setText(DiffBundle.message("option.ignore.policy.toolbar.text", value), false)
  putClientProperty(VALUE_RANGE, if (valueStart < 0) null else valueStart until valueStart + value.length)
}

/**
 * The position of the policy in the presentation text of [IgnorePolicyToolbarSelector].
 */
private val VALUE_RANGE: Key<IntRange> = Key.create("IgnorePolicyToolbarSelector.valueRange")

/**
 * Stands for the policy in the text pattern, to find where the policy starts in every translation.
 */
private const val VALUE_MARKER = ""
