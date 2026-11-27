// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.tabActions

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.composite
import com.intellij.openapi.fileEditor.impl.editorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.impl.fileEditorManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.ShadowAction
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.TextWithMnemonic
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.BadgeDotProvider
import com.intellij.ui.BadgeIcon
import com.intellij.ui.ComponentUtil
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.paint.useCopy
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.impl.JBEditorTabs
import com.intellij.ui.tabs.impl.MorePopupAware
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.util.BitUtil
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.RenderingHints
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import javax.swing.Icon
import javax.swing.JComponent

/**
 * Makes every tab of the file show the modified marker instead of the close button.
 * Put `true` in the user data of the [VirtualFile]. The tabs show the change on the next update of the tab actions.
 */
@ApiStatus.Internal
val ALWAYS_SHOW_MODIFIED_MARKER: Key<Boolean> = Key.create("editor.tab.always.show.modified.marker")

@ApiStatus.Internal
class CloseTab(
  component: JComponent,
  private val tab: TabInfo,
  parentDisposable: Disposable,
) : AnAction(), DumbAware {
  /** The key of [tab] now. A tab that enters another window gets a new key, so each use reads the key again. */
  private val key: EditorTabKeyImpl
    get() = checkNotNull(tab.editorTabKeyImpl) { "The tab is no editor tab: $tab" }

  /** The window that shows [tab] now. */
  private val editorWindow: EditorWindow
    get() = key.window

  init {
    ShadowAction(this, IdeActions.ACTION_CLOSE, component, parentDisposable)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val pinned = isPinned()
    val modified = isModified()
    e.presentation.putClientProperty(JBEditorTabs.MARK_MODIFIED_KEY, modified)
    e.presentation.isVisible = UISettings.getInstance().showCloseButton || pinned || (ExperimentalUI.isNewUI() && modified)
    e.presentation.icon = getIcon(isHovered = false)
    e.presentation.hoveredIcon = getIcon(isHovered = true)

    if (pinned && !Registry.get("ide.editor.tabs.interactive.pin.button").asBoolean() || isCloseActionRestricted()) {
      e.presentation.text = ""
      shortcutSet = CustomShortcutSet.EMPTY
    }
    else {
      if (pinned) {
        shortcutSet = CustomShortcutSet.EMPTY
        e.presentation.text = TextWithMnemonic.parse(IdeBundle.message("action.unpin.tab")).dropMnemonic(true).text
      }
      else {
        shortcutSet = KeymapUtil.getActiveKeymapShortcuts(IdeActions.ACTION_CLOSE)
        e.presentation.setText(IdeBundle.messagePointer("action.presentation.EditorTabbedContainer.text",
                                                        if (SystemInfo.isMac) "⌥" else "Alt+"))
      }
    }
  }

  private fun isPinned() = tab.composite.isPinned

  private fun isAlwaysModified() = tab.composite.file.getUserData(ALWAYS_SHOW_MODIFIED_MARKER) == true

  private fun isModified() = isAlwaysModified() || UISettings.getInstance().markModifiedTabsWithAsterisk && tab.composite.isModified

  /**
   * Whether to restrict the user to close the tab or not.
   * Restrict it only in new UI when a close button is not shown and
   * the file is not pinned and modified (blue dot shown in place of a close icon)
   */
  private fun isCloseActionRestricted() = ExperimentalUI.isNewUI() && !UISettings.getInstance().showCloseButton && !isPinned() && isModified()

  override fun actionPerformed(e: AnActionEvent) {
    if (isCloseActionRestricted()) {
      return
    }

    if (isPinned() && e.place == ActionPlaces.EDITOR_TAB) {
      if (Registry.`is`("ide.editor.tabs.interactive.pin.button")) {
        key.setPinned(false)
        ComponentUtil.getParentOfType(TabLabel::class.java, e.inputEvent?.component)?.updateTabActions()
      }
      return
    }

    if (ActionPlaces.EDITOR_TAB == e.place && !isAltClick(e)) {
      key.close()
      closeMorePopup(e)
      return
    }

    val file = tab.composite.file
    val fileEditorManager = tab.composite.project.fileEditorManager
    // FIXME[khb]: per-project workaround, will be removed
    //  The workspace manager gives the current window of the active project, and the manager of the tab is the fallback.
    //  The future form: `workspaceManager.currentWindow`, the current window of the one tree.
    val window = if (ActionPlaces.EDITOR_TAB == e.place) key.window
    else key.window.owner.workspaceManager?.currentWindow ?: fileEditorManager.currentWindow
    if (window != null) {
      if (isAltClick(e)) {
        val composites = window.fileList.mapNotNull { candidateFile ->
          if (candidateFile != file && !window.isFilePinned(candidateFile)) {
            window.getComposite(candidateFile)
          }
          else {
            null
          }
        }
        window.closeTabs(composites, EditorClosePurpose.USER)
      }
      else {
        fileEditorManager.closeFileWithChecks(file = file, window = window)
      }
    }

    closeMorePopup(e)
  }

  private fun isAltClick(e: AnActionEvent): Boolean {
    val inputEvent = e.inputEvent
    return inputEvent is MouseEvent && BitUtil.isSet(inputEvent.modifiersEx, InputEvent.ALT_DOWN_MASK)
  }

  private fun closeMorePopup(e: AnActionEvent) {
    (editorWindow.tabbedPane.tabs as MorePopupAware).let {
      val popup = PopupUtil.getPopupContainerFor(e.inputEvent?.component)
      if (popup != null) {
        popup.cancel()
        if (it.canShowMorePopup()) {
          it.showMorePopup()
        }
      }
    }
  }

  fun getIcon(isHovered: Boolean): Icon {
    if (!isHovered && isAlwaysModified()) {
      return AllIcons.General.Modified
    }
    val pinned = isPinned()
    return if (!ExperimentalUI.isNewUI()) {
      when {
        pinned -> AllIcons.Actions.PinTab
        isHovered -> CLOSE_HOVERED_ICON
        else -> CLOSE_ICON
      }
    }
    else {
      if (isHovered && !pinned && UISettings.getInstance().showCloseButton) {
        CLOSE_HOVERED_ICON
      }
      else {
        val showModifiedIcon = isModified()
        when {
          showModifiedIcon -> {
            if (pinned) {
              val pinIcon = AllIcons.Actions.PinTab
              val provider = BadgeDotProvider(x = 0.7, y = 0.2, radius = 3.0 / pinIcon.iconWidth)
              BadgeIcon(pinIcon, JBUI.CurrentTheme.IconBadge.INFORMATION, provider)
            }
            else {
              DotIcon(JBUI.CurrentTheme.IconBadge.INFORMATION)
            }
          }
          pinned -> AllIcons.Actions.PinTab
          else -> CLOSE_ICON
        }
      }
    }
  }
}

private class DotIcon(private val color: Color) : Icon {
   override fun getIconWidth() = JBUI.scale(13)

   override fun getIconHeight() = JBUI.scale(13)

   private val inset: Float
     get() = JBUIScale.scale(3.5f)

   private val diameter: Float
     get() = JBUIScale.scale(6.0f)

   override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
     g.useCopy { g2d ->
       g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

       val curInset = inset
       val curDiameter = diameter
       val circle = Ellipse2D.Float(x + curInset, y + curInset, curDiameter, curDiameter)

       g2d.color = color
       g2d.fill(circle)
     }
   }
 }

private val CLOSE_ICON: Icon
  get() = AllIcons.Actions.Close

private val CLOSE_HOVERED_ICON: Icon
  get() = AllIcons.Actions.CloseHovered