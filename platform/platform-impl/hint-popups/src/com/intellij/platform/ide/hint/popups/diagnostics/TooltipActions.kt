// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ShortcutSet
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.JBColor
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.icon
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.font
import org.jetbrains.compose.swing.style.foreground
import java.awt.Color
import java.awt.Font
import javax.swing.Icon

internal fun shortcutForeground(): Color = JBColor.namedColor("ToolTip.Actions.infoForeground", JBColor(0x99a4ad, 0x919191))

@OptIn(LowLevelLocalMachineAccess::class)
internal fun tooltipActionFont(): Font {
  val font = UIUtil.getToolTipFont()
  if (OS.CURRENT == OS.Windows || font != JBFont.label() || UISettings.getInstance().overrideLafFonts) return font

  return if (OS.CURRENT == OS.macOS || OS.CURRENT == OS.Linux) font.deriveFont(font.size - 1f) else font
}

@Composable
internal fun PopupIcon(icon: Icon, modifier: SwingModifier = SwingModifier) {
  Label("", modifier, style = { icon(icon) })
}

@Composable
internal fun ShortcutLabel(@NlsSafe shortcut: String, modifier: SwingModifier = SwingModifier) {
  Label(shortcut, modifier, style = {
    foreground(shortcutForeground())
    font(tooltipActionFont())
  })
}

@Composable
internal fun rememberActiveKeymapShortcuts(actionId: String): ShortcutSet = remember(actionId) { KeymapUtil.getActiveKeymapShortcuts(actionId) }

internal open class TooltipShortcutAction(private val onAction: (AnActionEvent) -> Unit) : AnAction(), HintManagerImpl.ActionToIgnore, DumbAware {
  override fun actionPerformed(e: AnActionEvent) {
    onAction(e)
  }
}

internal class RunTooltipActionShortcut(onAction: (AnActionEvent) -> Unit) : TooltipShortcutAction(onAction)

internal class ShowAllTooltipActionsShortcut(onAction: (AnActionEvent) -> Unit) : TooltipShortcutAction(onAction)

@Composable
internal fun ActionShortcut(
  editor: Editor,
  shortcuts: ShortcutSet,
  createAction: ((AnActionEvent) -> Unit) -> AnAction = ::TooltipShortcutAction,
  onAction: (AnActionEvent) -> Unit,
) {
  val currentOnAction by rememberUpdatedState(onAction)
  val action = remember { createAction { currentOnAction(it) } }

  DisposableEffect(editor, shortcuts, action) {
    val target = editor.contentComponent
    action.registerCustomShortcutSet(shortcuts, target)
    onDispose { action.unregisterCustomShortcutSet(target) }
  }
}
