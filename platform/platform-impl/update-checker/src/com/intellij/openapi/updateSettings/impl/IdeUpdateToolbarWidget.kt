// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeBundle
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.customization.NonCustomizableAction
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfoImpl
import com.intellij.ide.ui.laf.darcula.DarculaNewUIUtil
import com.intellij.ide.ui.laf.darcula.DarculaUIUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionHolder
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.RightAlignedToolbarAction
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.IdeUrlTrackingParametersProvider
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.AlignedPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.openapi.updateSettings.impl.productMigration.MIGRATION_RESTART_ACTION
import com.intellij.openapi.updateSettings.impl.productMigration.runMigrationCheck
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.impl.headertoolbar.MAIN_TOOLBAR_FOCUSABLE
import com.intellij.openapi.wm.impl.headertoolbar.isDarkHeader
import com.intellij.ui.ClientProperty
import com.intellij.ui.JBColor
import com.intellij.ui.components.PillButton
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.EmptySpacingConfiguration
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.GridLayout
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.gridLayout.VerticalAlign
import com.intellij.ui.dsl.gridLayout.builders.RowsGridBuilder
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil
import com.intellij.util.ui.accessibility.AccessibleContextUtil
import com.intellij.util.ui.launchOnShow
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.KeyEvent
import javax.accessibility.AccessibleAction
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.SwingUtilities
import javax.swing.UIManager

private const val WIDGET_CLICKED_KEY = "ide.update.toolbar.widget.clicked"

/**
 * Announces an available IDE update in the main toolbar instead of the [com.intellij.ide.actions.SettingsEntryPointAction] menu.
 *
 * Shown only for updates from the release channel and only while [IdeUpdateWidgetState.isUpdateAvailable] holds,
 * see [UpdateSettingsEntryPointActionProvider].
 */
internal class IdeUpdateToolbarWidget :
  DumbAwareAction(IdeBundle.message("update.toolbar.widget.text", ApplicationNamesInfo.getInstance().fullProductName)),
  CustomComponentAction, RightAlignedToolbarAction, NonCustomizableAction, ActionRemoteBehaviorSpecification.Frontend {

  private val status: IdeUpdateWidgetState.Status
    get() = IdeUpdateWidgetState.getInstance().status.value

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isVisible = e.place == ActionPlaces.MAIN_TOOLBAR && IdeUpdateWidgetState.isUpdateAvailable()
    e.presentation.isEnabled = IdeUpdateWidgetState.getInstance().isClickable()
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
    return UpdateButtonWrapper { component ->
      ActionManager.getInstance().tryToExecute(this@IdeUpdateToolbarWidget, null, component, place, false)
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    when (status) {
      IdeUpdateWidgetState.Status.AVAILABLE -> showUpdatePopup(e)
      IdeUpdateWidgetState.Status.RESTART -> {
        // a patch has restartAction only when ApplicationManager.getApplication().isRestartCapable()
        IdeUpdateWidgetState.getInstance().restartAction?.let { action ->
          if (action !== MIGRATION_RESTART_ACTION) {
            IdeUpdateUsageTriggerCollector.UPDATE_WIDGET_RESTART_CLICKED.log(e.project)
          }
          action.run()
        }
      }
      else -> return
    }

    PropertiesComponent.getInstance().setValue(WIDGET_CLICKED_KEY, true)
  }

  private fun showUpdatePopup(e: AnActionEvent) {
    val project = e.project ?: return

    // a PlatformUpdates.Loaded is not persisted between runs, so right after a restart it has to be loaded on demand
    val update = UpdateSettingsEntryPointActionProvider.getPlatformUpdateInfo()
                 ?: UpdateSettingsEntryPointActionProvider.reloadPlatformUpdateInfo(project)
                 ?: return

    val factory = JBPopupFactory.getInstance()
    val group = ActionManager.getInstance().getAction("IdeUpdateToolbarWidget.Popup") as ActionGroup
    // the actions get the update from UpdateButtonWrapper, which provides UPDATE_KEY
    val step = factory.createActionsStep(group, e.dataContext,
                                         ActionPlaces.getPopupPlace("IdeUpdateToolbarWidget"),
                                         false, true, null, null, false, -1, false)
    // the renderer is decorated before the list wraps it into ExpandedItemListCellRendererWrapper, so the wrapping stays single
    val popup = factory.createListPopup(project, step) { base -> DownloadUpdateRenderer(update, step, base) }
    popup.isShowSubmenuOnHover = true

    val component = e.inputEvent?.component ?: e.getData(PlatformDataKeys.CONTEXT_COMPONENT)
    if (component == null) {
      popup.showInFocusCenter()
    }
    else {
      // Don't show the popup when click with the opened popup already
      PopupUtil.setPopupToggleComponent(popup, component)
      AlignedPopup.showUnderneathWithoutAlignment(popup, component)
    }
  }
}

private class DownloadUpdateRenderer(
  private val update: PlatformUpdates.Loaded,
  private val step: ListPopupStep<Any>,
  private val base: ListCellRenderer<Any>,
) : ListCellRenderer<Any> {

  override fun getListCellRendererComponent(
    list: JList<out Any>?,
    value: Any?,
    index: Int,
    isSelected: Boolean,
    cellHasFocus: Boolean,
  ): Component {
    val action = (value as? AnActionHolder)?.action
    if (action !is DownloadUpdateAction) {
      return base.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
    }

    val title = step.getTextFor(value)
    val enabledItem = step.isSelectable(value)
    lateinit var titleLabel: JLabel
    var versionsLabel: JLabel? = null

    val content = panel {
      customizeSpacingConfiguration(EmptySpacingConfiguration()) {
        row {
          icon(AllIcons.Ide.Notification.PluginUpdate)
            .align(AlignY.TOP)
            .customize(UnscaledGaps(right = 6))

          panel {
            row {
              titleLabel = label(title)
                .applyToComponent {
                  foreground = UIUtil.getListForeground(isSelected, false)
                }
                .component
            }
            if (update.newBuild.distribution == null) {
              row {
                versionsLabel = label(IdeBundle.message("update.toolbar.widget.download.versions",
                                                        ApplicationInfo.getInstance().fullVersion, update.newBuild.version))
                  .applyToComponent { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
                  .component
              }
            }
          }
        }.enabled(enabledItem)
      }
    }
    content.isOpaque = false
    content.border = JBUI.Borders.empty(6, 0)

    val result = SelectablePanel.wrap(content, JBUI.CurrentTheme.Popup.BACKGROUND)
    PopupUtil.configListRendererFlexibleHeight(result)
    if (isSelected && enabledItem) {
      result.selectionColor = UIUtil.getListSelectionBackground(true)
    }

    AccessibleContextUtil.setCombinedName(result, titleLabel, " - ", versionsLabel)
    return result
  }
}

/**
 * The popup items are hidden outside the button popup, where [UPDATE_KEY] is not provided.
 */
internal abstract class UpdatePopupAction : DumbAwareAction() {

  protected val AnActionEvent.update: PlatformUpdates.Loaded?
    get() = getData(UPDATE_KEY)

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.update != null
  }

  final override fun actionPerformed(e: AnActionEvent) {
    actionPerformed(e, e.update ?: return)
  }

  protected abstract fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded)
}

internal class DownloadUpdateAction : UpdatePopupAction() {

  override fun createTemplatePresentation(): Presentation {
    return super.createTemplatePresentation().apply {
      text = UpdateMode.PATCH.actionText()
    }
  }

  override fun update(e: AnActionEvent) {
    super.update(e)

    val update = e.update ?: return
    val updateMode = getUpdateMode(update, null)

    e.presentation.text = (updateMode ?: UpdateMode.PATCH).actionText()
    // the migration runs the update check, so it needs no patch and no download button
    e.presentation.isEnabled = update.newBuild.distribution != null ||
                               updateMode != null && !PlatformUpdateDialog.isPatchWriteProtected(update)
  }

  override fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded) {
    val downloadUrl = update.newBuild.downloadUrl
    when {
      update.newBuild.distribution != null -> runMigrationCheck(e.project)

      UpdateSettingsEntryPointActionProvider.hasIncompatiblePlugins() ->
        UpdateSettingsEntryPointActionProvider.showPlatformUpdateDialog(e.project, update)

      update.patches != null -> PlatformUpdateDialog.startPatchTask(e.project, update, null, emptyList())
      downloadUrl != null -> BrowserUtil.browse(IdeUrlTrackingParametersProvider.getInstance().augmentUrl(downloadUrl))
    }
  }
}

internal class WhatsNewAction : UpdatePopupAction() {

  override fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded) {
    UpdateSettingsEntryPointActionProvider.showPlatformUpdateDialog(e.project, update)
  }
}

internal class SkipThisUpdateAction : UpdatePopupAction() {

  override fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded) {
    UpdateSettingsEntryPointActionProvider.skipUpdate(update)
  }
}

internal class ConfigureUpdatesAction : UpdatePopupAction() {

  override fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded) {
    ShowSettingsUtil.getInstance().editConfigurable(e.getData(PlatformDataKeys.CONTEXT_COMPONENT), UpdateSettingsConfigurable(false))
  }
}

internal class RemindMeLaterAction : UpdatePopupAction() {

  override fun actionPerformed(e: AnActionEvent, update: PlatformUpdates.Loaded) {
    IdeUpdateWidgetState.getInstance().remindMeLater()
    if (update.newBuild.distribution != null) {
      // the plugin updates of a migration build are for this IDE
      UpdateSettingsEntryPointActionProvider.clearPlatformUpdateInfo()
    }
    else {
      UpdateSettingsEntryPointActionProvider.clearUpdatesInfo()
    }
  }
}

private val UPDATE_KEY = DataKey.create<PlatformUpdates.Loaded>("IdeUpdateToolbarWidget.update")

private fun IdeUpdateWidgetState.Status.buttonText(): @NlsContexts.Button String {
  return when (this) {
    IdeUpdateWidgetState.Status.NONE -> ""
    IdeUpdateWidgetState.Status.AVAILABLE -> IdeBundle.message("update.toolbar.widget.text",
                                                               ApplicationNamesInfo.getInstance().fullProductName)
    IdeUpdateWidgetState.Status.DOWNLOADING -> IdeBundle.message("update.toolbar.widget.downloading.text")
    IdeUpdateWidgetState.Status.RESTART -> IdeBundle.message("update.toolbar.widget.restart.text")
  }
}

private fun IdeUpdateWidgetState.Status.buttonTooltip(): @NlsContexts.Tooltip String? {
  return when (this) {
    IdeUpdateWidgetState.Status.NONE -> null
    IdeUpdateWidgetState.Status.AVAILABLE -> IdeBundle.message("update.toolbar.widget.tooltip")
    IdeUpdateWidgetState.Status.DOWNLOADING -> null
    IdeUpdateWidgetState.Status.RESTART -> IdeBundle.message("update.toolbar.widget.restart.tooltip")
  }
}

/**
 * Prevent button vertical stretching
 *
 * @see com.intellij.platform.trialPromotion.idesWithFreeTier.TrialStateButtonWrapper
 */
private class UpdateButtonWrapper(private val onClick: (JComponent) -> Unit) : JPanel(GridLayout()), UiDataProvider {

  private val button: PillButton = PillButton()
  private var status: IdeUpdateWidgetState.Status = IdeUpdateWidgetState.Status.AVAILABLE

  init {
    isOpaque = false

    button.addActionListener { onClick(button) }
    button.prototypeTexts = IdeUpdateWidgetState.Status.entries.map { it.buttonText() }

    ClientProperty.put(this, MAIN_TOOLBAR_FOCUSABLE, true)
    addFocusListener(object : FocusListener {
      override fun focusGained(e: FocusEvent?) = repaint()
      override fun focusLost(e: FocusEvent?) = repaint()
    })
    DumbAwareAction.create { onClick(button) }
      .registerCustomShortcutSet(CustomShortcutSet(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER), this)

    // applied once synchronously, so the toolbar lays the button out with its final text right away, and then tracked while shown
    applyStatus(IdeUpdateWidgetState.getInstance().status.value)
    button.launchOnShow("IdeUpdateButton") {
      val state = IdeUpdateWidgetState.getInstance()
      state.whileWidgetShown {
        state.status.collect { newStatus ->
          val isRestartReady = newStatus == IdeUpdateWidgetState.Status.RESTART && status != newStatus
          applyStatus(newStatus)
          if (isRestartReady && AccessibleAnnouncerUtil.isAnnouncingAvailable() &&
              SwingUtilities.isDescendingFrom(button, IdeFocusManager.getGlobalInstance().lastFocusedFrame?.component)) {
            AccessibleAnnouncerUtil.announce(this@UpdateButtonWrapper, button.text, false)
          }
        }
      }
    }
    updateColorState()

    RowsGridBuilder(this)
      .resizableRow()
      .cell(button, verticalAlign = VerticalAlign.CENTER, gaps = UnscaledGaps(top = 3, left = 10, bottom = 3, right = 10))
  }

  private fun applyStatus(status: IdeUpdateWidgetState.Status) {
    this.status = status
    isEnabled = IdeUpdateWidgetState.getInstance().isClickable()
    button.isEnabled = isEnabled
    button.text = status.buttonText()
    button.toolTipText = status.buttonTooltip()
  }

  override fun paintComponent(g: Graphics) {
    super.paintComponent(g)
    if (isFocusOwner) {
      val ring = button.bounds
      val offset = DarculaUIUtil.BW.get() + JBUIScale.scale(1)
      ring.grow(offset, offset)
      DarculaNewUIUtil.drawRoundedRectangle(g, ring, JBUI.CurrentTheme.Focus.focusColor(), ring.height.toFloat(), DarculaUIUtil.BW.float)
    }
  }

  override fun uiDataSnapshot(sink: DataSink) {
    // the popup actions are registered in XML, so the update they act on is passed through the data context
    sink.lazy(UPDATE_KEY) { UpdateSettingsEntryPointActionProvider.getPlatformUpdateInfo() }
  }

  override fun updateUI() {
    super.updateUI()
    updateColorState()
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = AccessibleUpdateButtonWrapper()
    }
    return accessibleContext
  }

  private fun updateColorState() {
    // Reached when the field is not initialized yet
    @Suppress("SENSELESS_COMPARISON")
    if (button != null) {
      button.setColorState(if (forceDarkColors()) createDarkBlue() else PillButton.BLUE)
    }
  }

  private inner class AccessibleUpdateButtonWrapper : AccessibleJPanel(), AccessibleAction {

    override fun getAccessibleName(): String {
      return button.text ?: IdeBundle.message("update.toolbar.widget.accessible.name")
    }

    override fun getAccessibleDescription(): String? = button.toolTipText?.takeUnless { it.equals(button.text, ignoreCase = true) }

    override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PUSH_BUTTON

    override fun getAccessibleAction(): AccessibleAction = this

    override fun getAccessibleActionCount(): Int = 1

    override fun getAccessibleActionDescription(i: Int): String? = if (i == 0) UIManager.getString("AbstractButton.clickText") else null

    override fun doAccessibleAction(i: Int): Boolean {
      return if (i == 0 && button.isEnabled) {
        onClick(button)
        true
      }
      else {
        false
      }
    }
  }
}

private fun forceDarkColors(): Boolean {
  val theme = (LafManager.getInstance().currentUIThemeLookAndFeel as? UIThemeLookAndFeelInfoImpl)?.theme ?: return false
  return isDarkHeader() && !theme.isDark
}

/**
 * Uses default dark color if Light theme is used (because of the dark main toolbar)
 */
private fun createDarkBlue(): PillButton.ColorState {
  return object : PillButton.ColorState {
    override val foreground: Color?
      get() = calcColor(PillButton.BLUE.foreground)
    override val background: Color?
      get() = calcColor(PillButton.BLUE.background)
    override val borderColor: Color?
      get() = calcColor(PillButton.BLUE.borderColor)
    override val hoverForeground: Color?
      get() = calcColor(PillButton.BLUE.hoverForeground)
    override val hoverBackground: Color?
      get() = calcColor(PillButton.BLUE.hoverBackground)
    override val hoverBorderColor: Color?
      get() = calcColor(PillButton.BLUE.hoverBorderColor)

    private fun calcColor(color: Color?): Color? {
      var c: JBColor = color as? JBColor ?: return null
      c = c.defaultColor as? JBColor ?: return null
      return c.darkVariant
    }
  }
}
