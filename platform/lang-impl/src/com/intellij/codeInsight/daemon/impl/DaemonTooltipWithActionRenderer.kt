// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.daemon.DaemonBundle
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.codeInsight.hint.TooltipContent
import com.intellij.ide.TooltipEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.impl.ActionMenuItem
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.TooltipAction
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.util.ui.Html
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.KeyStroke
import javax.swing.MenuSelectionManager


val runActionCustomShortcutSet: CustomShortcutSet = CustomShortcutSet(KeyStroke.getKeyStroke(
  /* keyCode = */ KeyEvent.VK_ENTER,
  /* modifiers = */ KeyEvent.SHIFT_DOWN_MASK or KeyEvent.ALT_DOWN_MASK,
))


internal class DaemonTooltipWithActionRenderer(
  @NlsContexts.Tooltip text: String?,
  private val tooltipAction: TooltipAction?,
  width: Int,
  comparable: Array<out Any?>,
  private val severityIcon: Icon?,
) : DaemonTooltipRenderer(text, width, comparable) {
  override fun dressDescription(editor: Editor, tooltipText: @NlsContexts.Tooltip String, expand: Boolean): String {
    if (!isActiveHtml(myText!!) || expand) {
      return super.dressDescription(editor, tooltipText, expand)
    }

    val problems = getProblems(tooltipText)
    @NlsSafe val text = problems.joinToString(UIUtil.BORDER_LINE) {
      val ref = getLinkRef(it)
      if (ref != null) {
        getHtmlForProblemWithLink(it)
      }
      else {
        UIUtil.getHtmlBody(Html(it).setKeepFont(true))
      }
    }

    return text
  }

  @Suppress("HardCodedStringLiteral")
  override fun getHtmlForProblemWithLink(@NlsContexts.Tooltip problem: String): @NlsContexts.Tooltip String {
    //remove "more... (keymap)" info

    val html = Html(problem).setKeepFont(true)
    val extendMessage = DaemonBundle.message("inspection.extended.description")
    @NlsSafe var textToProcess = UIUtil.getHtmlBody(html)
    val indexOfMore = textToProcess.indexOf(extendMessage)
    val keymapStartIndex = if (indexOfMore >= 0) textToProcess.indexOf("(", indexOfMore) else -1
    if (keymapStartIndex > 0) {
      val keymapEndIndex = textToProcess.indexOf(")", keymapStartIndex)
      if (keymapEndIndex > 0) {
        textToProcess = textToProcess.substring(0, keymapStartIndex) + textToProcess.substring(keymapEndIndex + 1, textToProcess.length)
      }
    }
    textToProcess = textToProcess.replace(extendMessage, "")
    val clearance = JBUI.scale(PopupLayoutConstraints.DESCRIPTION_TOGGLE_CLEARANCE)
    return HtmlChunk.div().attr("style", "padding-right: ${clearance}pt").addRaw(textToProcess).toString()
  }

  override fun createContent(
    html: @NlsContexts.Tooltip String,
    expanded: Boolean,
    active: Boolean,
  ): TooltipContent = TooltipContent(
    html = html,
    expanded = expanded,
    active = active,
    descriptionToggle = isActiveHtml(myText!!),
    action = tooltipAction,
    icon = severityIcon,
    diagnostic = true,
  )

  override fun createRenderer(text: String?, width: Int): LineTooltipRenderer {
    return DaemonTooltipWithActionRenderer(text, tooltipAction, width, equalityObjects, severityIcon)
  }

  override fun canAutoHideOn(event: TooltipEvent): Boolean {
    if (event.action is HintManagerImpl.ActionToIgnore) {
      return false
    }
    if (MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) {
      return false
    }

    val inputEvent = event.inputEvent
    if (inputEvent is MouseEvent) {
      val source = inputEvent.source
      if (source is ActionMenuItem && source.anAction is HintManagerImpl.ActionToIgnore) {
        return false
      }
    }

    return super.canAutoHideOn(event)
  }

  override fun isContentAction(dressedText: String): Boolean {
    return super.isContentAction(dressedText) || tooltipAction != null
  }
}
