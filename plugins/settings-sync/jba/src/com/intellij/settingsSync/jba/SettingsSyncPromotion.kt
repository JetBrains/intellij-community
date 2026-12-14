package com.intellij.settingsSync.jba

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.options.newEditor.SettingsDialogListener
import com.intellij.openapi.options.newEditor.SettingsEditor
import com.intellij.openapi.options.newEditor.SettingsTreeView
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.settingsSync.core.SettingsSyncBundle
import com.intellij.settingsSync.core.SettingsSyncEventListener
import com.intellij.settingsSync.core.SettingsSyncEvents
import com.intellij.settingsSync.core.SettingsSyncLocalSettings
import com.intellij.settingsSync.core.SettingsSyncSettings
import com.intellij.settingsSync.core.communicator.RemoteCommunicatorHolder
import com.intellij.settingsSync.core.statistics.SettingsSyncEventsStatistics
import com.intellij.ui.GotItTooltip
import com.intellij.ui.treeStructure.SimpleNode
import com.intellij.ui.treeStructure.filtered.FilteringTreeStructure
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import java.awt.Point
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath
import kotlin.math.min

class SettingsSyncPromotion : SettingsDialogListener {
  override fun afterApply(settingsEditor: SettingsEditor, modifiedConfigurableIds: Set<String>) {
    if (SettingsSyncSettings.Companion.getInstance().syncEnabled
        || SettingsSyncLocalSettings.Companion.getInstance().knownAndAppliedServerId != null
        || !Registry.Companion.`is`("settingsSync.promotion.in.settings", false)) {
      return
    }

    val gotItTooltip = GotItTooltip("settings.sync.in.settings",
                                    SettingsSyncBundle.message("promotion.in.settings.text"),
                                    parentDisposable = settingsEditor)
    if (!gotItTooltip.canShow()) {
      Disposer.dispose(gotItTooltip)
      return  // It was already shown once
    }

    val settingsTree = settingsEditor.treeView.tree
    // Match by the extension point ID: a display name can create a configurable or load a bundle of an unloaded plugin.
    fun findSettingsSyncPath(): TreePath? =
      TreeUtil.treePathTraverser(settingsTree).find { path ->
        (getConfigurable(path) as? ConfigurableWrapper)?.extensionPoint?.id == SETTINGS_SYNC_CONFIGURABLE_ID
      }

    val settingsSyncPath = findSettingsSyncPath()
    if (settingsSyncPath == null) {
      Disposer.dispose(gotItTooltip)
      return
    }

    // mark it as shown, to not show it again, not depending on the way how it is closed
    Disposer.register(gotItTooltip) { gotItTooltip.gotIt() }
    promotionShownThisSession = true
    settingsTree.scrollPathToVisible(settingsSyncPath)

    var lastPoint: Point? = null
    gotItTooltip
      .withHeader(SettingsSyncBundle.message("promotion.in.settings.header"))
      .withButtonLabel(SettingsSyncBundle.message("promotion.in.settings.open"))
      .withSecondaryButton(SettingsSyncBundle.message("promotion.in.settings.skip")) {
        SettingsSyncEventsStatistics.PROMOTION_IN_SETTINGS.log(SettingsSyncEventsStatistics.PromotionInSettingsEvent.SKIP)
      }
      .withGotItButtonAction {
        invokeLater(ModalityState.stateForComponent(settingsEditor)) {
          findSettingsSyncPath()?.let(::getConfigurable)?.let(settingsEditor::select)
        }
        SettingsSyncEventsStatistics.PROMOTION_IN_SETTINGS.log(SettingsSyncEventsStatistics.PromotionInSettingsEvent.GO_TO_SETTINGS_SYNC)
      }
      .withPosition(Balloon.Position.atRight)
      .show(settingsTree) { _, _ ->
        // The tree can reload while the tooltip is open, so the path may have no bounds temporarily.
        val pathBounds = findSettingsSyncPath()?.let(settingsTree::getPathBounds)
        if (pathBounds != null) {
          val x = pathBounds.x + min(pathBounds.width, JBUI.scale(150))
          lastPoint = Point(x, pathBounds.y + pathBounds.height / 2)
        }
        lastPoint ?: Point(0, 0)
      }

    SettingsSyncEventsStatistics.PROMOTION_IN_SETTINGS.log(SettingsSyncEventsStatistics.PromotionInSettingsEvent.SHOWN)

    SettingsSyncEvents.Companion.getInstance().addListener(object : SettingsSyncEventListener {
      override fun loginStateChanged() {
        if (RemoteCommunicatorHolder.getCurrentUserData() != null) {
          SettingsSyncEventsStatistics.PROMOTION_IN_SETTINGS.log(SettingsSyncEventsStatistics.PromotionInSettingsEvent.LOGGED_IN)
        }
      }

      override fun enabledStateChanged(syncEnabled: Boolean) {
        if (syncEnabled) {
          SettingsSyncEventsStatistics.PROMOTION_IN_SETTINGS.log(SettingsSyncEventsStatistics.PromotionInSettingsEvent.ENABLED)
          SettingsSyncEvents.Companion.getInstance().removeListener(this)
        }
      }
    }, parentDisposable = settingsEditor)
  }

  private fun getConfigurable(path: TreePath): Configurable? {
    val lastNode = path.lastPathComponent as? DefaultMutableTreeNode ?: return null
    val filteringNode = lastNode.userObject as? FilteringTreeStructure.FilteringNode ?: return null
    val delegate = filteringNode.delegate as? SimpleNode ?: return null
    return SettingsTreeView.getConfigurable(delegate)
  }

  companion object {
    private const val SETTINGS_SYNC_CONFIGURABLE_ID = "settings.sync"

    var promotionShownThisSession = false
  }
}