// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.hint.HintManagerImpl.ActionToIgnore
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ToolbarLabelAction
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.ui.components.JBLabel
import com.intellij.ui.util.preferredWidth
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.event.KeyEvent
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingConstants

private const val NAVIGATION_PLACE = "DefinitionChooser"

internal class DefinitionSwitcher<T>(
  elements: Array<T>,
  private val component: JComponent,
  private val onUpdate: (T) -> Unit,
) {
  var elements: Array<T> = elements
    set(value) {
      field = value
      maxLabelSize = getMaxLabelSize()
    }

  private var maxLabelSize = getMaxLabelSize()
  private fun jbEmptyBorder() = JBUI.Borders.empty(0, PopupLayoutConstraints.SWITCHER_LABEL_PADDING)

  private fun getMaxLabelSize(): Dimension {
    val label = JBLabel().withFont(JBUI.Fonts.label(12f)).withBorder(jbEmptyBorder())
    val maxWidth = (1..elements.size).maxOf {
      label.text = "${it}/${elements.size}"
      label.preferredWidth
    }
    return Dimension(maxWidth, JBUI.scale(PopupLayoutConstraints.LINE_HEIGHT))
  }

  var index: Int = 0
  fun getCurrentElement(): T = elements[index]

  fun createToolbar(additionalAction: AnAction? = null): ActionToolbar {
    val group = DefaultActionGroup()
    val back = navigationAction(CodeInsightBundle.messagePointer("quick.definition.back"), AllIcons.General.ArrowLeft, -1).apply {
      registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0)), component)
    }
    group.add(back)

    group.add(object : ToolbarLabelAction() {
      override fun createCustomComponent(
        presentation: Presentation,
        place: String,
      ): JComponent =
        (super.createCustomComponent(presentation, place) as JBLabel).apply {
          border = jbEmptyBorder()
          font = JBUI.Fonts.label(12f)
          horizontalAlignment = SwingConstants.CENTER
        }

      override fun update(e: AnActionEvent) {
        super.update(e)
        val presentation = e.presentation
        if (elements.isNotEmpty()) {
          presentation.text = (index + 1).toString() + "/" + elements.size
          presentation.isVisible = true
        }
        else {
          presentation.isVisible = false
        }
      }

      override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
        super.updateCustomComponent(component, presentation)
        component.preferredSize = maxLabelSize
      }

      override fun getActionUpdateThread(): ActionUpdateThread {
        return ActionUpdateThread.EDT
      }
    })

    val forward = navigationAction(CodeInsightBundle.messagePointer("quick.definition.forward"),
                                   AllIcons.General.ArrowRight, 1).apply {
      registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0)), component)
    }
    group.add(forward)

    if (additionalAction != null) {
      group.add(additionalAction)
    }

    return ActionManager.getInstance().createActionToolbar(NAVIGATION_PLACE, group, true).apply {
      setReservePlaceAutoPopupIcon(false)
      setMinimumButtonSize(JBUI.size(PopupLayoutConstraints.TOOLBAR_BUTTON_HOVER_SIZE))
      (this as? ActionToolbarImpl)?.setActionButtonBorder(
        PopupLayoutConstraints.TOOLBAR_BUTTON_HOVER_INSET,
        PopupLayoutConstraints.TOOLBAR_BUTTON_HOVER_INSET,
      )
      targetComponent = component
    }
  }

  private fun navigationAction(name: Supplier<String>, icon: Icon, direction: Int): AnAction {
    return object : AnAction(name, icon), ActionToIgnore {
      override fun actionPerformed(e: AnActionEvent) {
        val i = index + direction
        index = when {
          i >= elements.size -> 0
          i < 0 -> elements.size - 1
          else -> i
        }
        onUpdate(getCurrentElement())
      }

      override fun getActionUpdateThread(): ActionUpdateThread {
        return ActionUpdateThread.BGT
      }
    }
  }
}
