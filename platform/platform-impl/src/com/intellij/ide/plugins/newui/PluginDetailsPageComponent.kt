// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceJavaStaticMethodWithKotlinAnalog")

package com.intellij.ide.plugins.newui

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.impl.ProjectUtil.getProjectForComponent
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.LinkPanel
import com.intellij.ide.plugins.MultiPanel
import com.intellij.ide.plugins.PluginEnableDisableAction
import com.intellij.ide.plugins.PluginEnabledState
import com.intellij.ide.plugins.PluginInfoProvider
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginManagerCore.looksLikePlatformPluginAlias
import com.intellij.ide.plugins.PluginManagerUiMetric
import com.intellij.ide.plugins.PluginManagerUiTracker
import com.intellij.ide.plugins.TagPanel
import com.intellij.ide.plugins.api.ReviewsPageContainer
import com.intellij.ide.plugins.marketplace.statistics.PluginManagerUsageCollector.pluginCardOpened
import com.intellij.ide.plugins.marketplace.statistics.PluginManagerUsageCollector.pluginInstallButtonClicked
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerButtonType
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerSide
import com.intellij.ide.plugins.marketplace.utils.MarketplaceUrls.getPluginHomepage
import com.intellij.ide.plugins.marketplace.utils.MarketplaceUrls.getPluginReviewNoteUrl
import com.intellij.ide.plugins.marketplace.utils.MarketplaceUrls.getPluginWriteReviewUrl
import com.intellij.ide.plugins.newui.ListPluginComponent.Companion.shouldHidePluginUpdateSourceUI
import com.intellij.ide.plugins.newui.PluginsViewCustomizer.PluginDetailsCustomizer
import com.intellij.ide.plugins.newui.SelectionBasedPluginModelAction.OptionButtonController
import com.intellij.ide.plugins.newui.buttons.InstallOptionButton
import com.intellij.ide.setToolTipText
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.ApplicationInfoImpl
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.getPresentableName
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.util.text.Strings
import com.intellij.platform.ide.impl.feedback.PlatformFeedbackDialogs
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.sync.OverflowSemaphore
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColorUtil
import com.intellij.ui.HelpIdAwareLinkListener
import com.intellij.ui.InlineBannerBase
import com.intellij.ui.LicensingFacade
import com.intellij.ui.SideBorder
import com.intellij.ui.border.CustomLineBorder
import com.intellij.ui.components.DropDownLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollBar
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.labels.LinkListener
import com.intellij.ui.components.panels.ListLayout
import com.intellij.ui.components.panels.ListLayout.Companion.horizontal
import com.intellij.ui.components.panels.ListLayout.Companion.vertical
import com.intellij.ui.components.panels.NonOpaquePanel
import com.intellij.ui.components.panels.OpaquePanel
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.dsl.builder.HyperlinkEventAction
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.components.DslLabel
import com.intellij.ui.dsl.builder.components.DslLabelType
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.scale.JBUIScale.scale
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsFactory
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.UiDecorator
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.system.OS
import com.intellij.util.ui.AsyncProcessIcon.BigCentered
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil.labelFont
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.components.BorderLayoutPanel
import com.intellij.util.ui.launchOnShow
import com.intellij.xml.util.XmlStringUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Insets
import java.awt.event.ActionEvent
import java.util.Collections
import java.util.function.Consumer
import java.util.function.Supplier
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.UIManager
import javax.swing.plaf.InsetsUIResource
import javax.swing.plaf.TabbedPaneUI
import javax.swing.plaf.UIResource
import javax.swing.text.View
import javax.swing.text.html.ImageView
import javax.swing.text.html.ParagraphView
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeSource

@ApiStatus.Internal
class PluginDetailsPageComponent private constructor(
  private val pluginModel: PluginModelFacade,
  private val searchListener: LinkListener<Any>,
  private val isMarketplace: Boolean,
  private val customizationStrategy: PluginDetailsPageCustomizationStrategy,
  operationLauncherOverride: OperationLauncherOverride?,
  internal val useSecondaryButtons: Boolean,
  internal val useBadgeTags: Boolean,
  internal val layout: PluginDetailsPageLayout,
  private val pluginsAutoUpdateEnabledProvider: (() -> Boolean)? = null,
) : MultiPanel() {
  @JvmOverloads
  constructor(
    pluginModel: PluginModelFacade,
    searchListener: LinkListener<Any>,
    isMarketplace: Boolean,
    customizationStrategy: PluginDetailsPageCustomizationStrategy = DefaultPluginDetailsPageCustomizationStrategy,
  ) : this(pluginModel, searchListener, isMarketplace, customizationStrategy, null, false, false, PluginDetailsPageLayout.Legacy)

  internal constructor(
    pluginModel: PluginModelFacade,
    searchListener: LinkListener<Any>,
    isMarketplace: Boolean,
    customizationStrategy: PluginDetailsPageCustomizationStrategy,
    operationLauncher: PluginOperationLauncher,
    operationUiBridge: PluginOperationUiBridge? = null,
    secondaryButtons: Boolean = false,
    badgeTags: Boolean = false,
    layout: PluginDetailsPageLayout = PluginDetailsPageLayout.Legacy,
    pluginsAutoUpdateEnabledProvider: (() -> Boolean)? = null,
  ) : this(
    pluginModel,
    searchListener,
    isMarketplace,
    customizationStrategy,
    OperationLauncherOverride(operationLauncher, operationUiBridge),
    secondaryButtons,
    badgeTags,
    layout,
    pluginsAutoUpdateEnabledProvider,
  )

  @Suppress("OPT_IN_USAGE")
  private val limitedDispatcher = Dispatchers.IO.limitedParallelism(2)

  private val loadingIcon = BigCentered(IdeBundle.message("progress.text.loading"))

  private var emptyPanel: JBPanelWithEmptyText? = null

  private var tabbedPane: PluginDetailsTabs? = null

  private var rootPanel: OpaquePanel? = null
  private var panel: OpaquePanel? = null
  private var iconLabel: JLabel? = null
  private val nameComponent = createNameComponent()
  private val additionalTextLabel = JLabel()
  private var nameAndButtons: BaselinePanel? = null
  private var restartButton: JButton? = null
  private var installButton: PluginInstallButton? = null
  private val mySuggestedIdeBanner = SuggestedIdeBanner()
  private var updateButton: JButton? = null
  private var updateModeButton: PluginUpdateModeButton? = null
  private var gearButton: JComponent? = null
  private var myEnableDisableButton: JButton? = null
  private var myUninstallButton: JButton? = null
  private var errorComponent: ErrorComponent? = null
  private var loadingErrors: List<HtmlChunk> = emptyList()
  private var expectedExplanations: List<@Nls String> = emptyList()
  private var version: JTextField? = null
  private var isEnabledForProject: JLabel? = null
  private var versionSize: JLabel? = null
  private var tagPanel: TagPanel? = null

  private var date: JLabel? = null
  private var rating: JLabel? = null
  private var downloads: JLabel? = null
  private var myVersion1: JBLabel? = null
  private var myVersion2: JLabel? = null
  private var mySize: JLabel? = null
  private var myPluginId: JLabel? = null
  private var myPluginUpdateSourcePanel: JPanel? = null
  private var myPluginUpdateSource: DropDownLink<PluginUpdateSource?>? = null
  private var requiredPlugins: JEditorPane? = null
  private var customRepoForDebug: JLabel? = null

  private var author: LinkPanel? = null
  private var controlledByOrgNotification: BorderLayoutPanel? = null
  private var platformIncompatibleNotification: BorderLayoutPanel? = null
  private var uninstallFeedbackNotification: BorderLayoutPanel? = null
  private var disableFeedbackNotification: BorderLayoutPanel? = null
  private val sentFeedbackPlugins = HashSet<PluginId>()
  private val licensePanel = LicensePanel(false)
  private val customLicensePanel = JPanel(BorderLayout()).apply {
    isOpaque = false
    isVisible = false
  }
  private val unavailableWithoutSubscriptionBanner: InlineBannerBase? = UnavailableWithoutSubscriptionComponent.getBanner()
  private val partiallyAvailableBanner: InlineBannerBase? = PartiallyAvailableComponent.getBanner()
  private var homePage: LinkPanel? = null
  private var forumUrl: LinkPanel? = null
  private var licenseUrl: LinkPanel? = null
  private var pluginReportUrl: LinkPanel? = null
  private var vendorInfoPanel: VendorInfoPanel? = null
  private var bugtrackerUrl: LinkPanel? = null
  private var documentationUrl: LinkPanel? = null
  private var sourceCodeUrl: LinkPanel? = null
  private var suggestedFeatures: SuggestedComponent? = null
  private var unknownUpdateSourceBanner: UpdateSourceBanner? = null
  private var isUnknownUpdateSourceWarningRequested = false
  private var updateSourceInitializedBanner: UpdateSourceBanner? = null
  private lateinit var bottomScrollPane: JBScrollPane
  private val scrollPanes = ArrayList<JBScrollPane>()
  private var descriptionComponent: JEditorPane? = null
  private var description: @NlsSafe String? = null
  private var changeNotesPanel: ChangeNotes? = null
  private var myChangeNotesEmptyState: JBPanelWithEmptyText? = null
  private var myImagesComponent: PluginImagesComponent? = null
  private var reviewPanel: ReviewCommentListContainer? = null
  private var reviewNextPageButton: JButton? = null
  private var indicator: OneLineProgressIndicator? = null
  private var readOnlyProgressRequested: PluginProgressState? = null
  private var readOnlyIndicator: OneLineProgressIndicator? = null
  private var readOnlyPreparedUpdate: PluginPreparedUpdateState? = null

  private var plugin: PluginUiModel? = null
  private var isPluginAvailable = false
  private var isPluginCompatible = false
  private var updateDescriptor: PluginUiModel? = null
  private var installedDescriptorForMarketplace: PluginUiModel? = null

  private var showComponent: ListPluginComponent? = null

  private val customizer: PluginDetailsCustomizer

  private var enableDisableController: OptionButtonController<PluginDetailsPageComponent>? = null

  private val pluginManagerCustomizer: PluginManagerCustomizer?
  private val notificationsUpdateSemaphore = OverflowSemaphore(overflow = BufferOverflow.DROP_OLDEST)
  private val tabsDisposable = Disposer.newDisposable("Plugin details tabs")
  private val coroutineScope = pluginModel.getModel().coroutineScope.childScope("Plugin details")
  private val operationLauncher = operationLauncherOverride?.launcher ?: PluginOperationLauncher(coroutineScope)
  private val operationUi = operationLauncherOverride?.operationUiBridge?.createHandle(this) ?: PluginOperationUiHandle(this)
  private val showPluginSemaphore = OverflowSemaphore(overflow = BufferOverflow.DROP_OLDEST)
  private var detached = false

  private fun isCurrentPlugin(pluginUiModel: PluginUiModel): Boolean = !detached && plugin === pluginUiModel // FIXME IJPL-256495

  private val tracker: PluginManagerUiTracker = PluginManagerUiTracker()

  init {
    nameAndButtons = BaselinePanel(12, false)
    customizer = try {
      getPluginsViewCustomizer().getPluginDetailsCustomizer(pluginModel.getModel())
    }
    catch (e: Exception) {
      LOG.error("Error while getting plugin details customizer", e)
      NoOpPluginsViewCustomizer.getPluginDetailsCustomizer(pluginModel.getModel())
    }
    pluginManagerCustomizer = PluginManagerCustomizer.getInstance()

    createPluginPanel()
    select(1, true)
    setEmptyState(EmptyState.NONE_SELECTED)
  }

  companion object {
    private val LOG = logger<PluginDetailsPageComponent>()

    @JvmStatic
    fun createDescriptionComponent(imageViewHandler: Consumer<in View>?): JEditorPane {
      val kit = HTMLEditorKitBuilder().withViewFactoryExtensions({ e, view ->
                                                                   if (view is ParagraphView) {
                                                                     return@withViewFactoryExtensions object : ParagraphView(e) {
                                                                       init {
                                                                         super.setLineSpacing(0.3f)
                                                                       }

                                                                       override fun setLineSpacing(ls: Float) {
                                                                       }
                                                                     }
                                                                   }
                                                                   if (imageViewHandler != null && view is ImageView) {
                                                                     imageViewHandler.accept(view)
                                                                   }
                                                                   view
                                                                 }).build()

      val sheet = kit.styleSheet
      sheet.addRule("ul { margin-left-ltr: 30; margin-right-rtl: 30; }")
      sheet.addRule("a { color: " + ColorUtil.toHtmlColor(JBUI.CurrentTheme.Link.Foreground.ENABLED) + "; }")
      sheet.addRule("h4 { font-weight: bold; }")
      sheet.addRule("strong { font-weight: bold; }")
      sheet.addRule("p { margin-bottom: 6px; }")

      val font = labelFont

      val size = font.size
      sheet.addRule("h3 { font-size: " + (size + 3) + "; font-weight: bold; }")
      sheet.addRule("h2 { font-size: " + (size + 5) + "; font-weight: bold; }")
      sheet.addRule("h1 { font-size: " + (size + 9) + "; font-weight: bold; }")
      sheet.addRule("h0 { font-size: " + (size + 12) + "; font-weight: bold; }")

      val editorPane = JEditorPane()
      editorPane.isEditable = false
      editorPane.isOpaque = false
      editorPane.border = JBUI.Borders.empty()
      editorPane.contentType = "text/html"
      editorPane.editorKit = kit
      editorPane.addHyperlinkListener(HelpIdAwareLinkListener.getInstance())

      return editorPane
    }
  }

  private class OperationLauncherOverride(
    val launcher: PluginOperationLauncher,
    val operationUiBridge: PluginOperationUiBridge?,
  )

  val descriptorForActions: PluginUiModel?
    get() = if (!isMarketplace || installedDescriptorForMarketplace == null) plugin else installedDescriptorForMarketplace

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun detach() {
    if (detached) return
    detached = true

    pluginModel.getModel().removeDetailPanel(this)
    operationUi.detach()

    val currentDescriptor = descriptorForActions
    val currentIndicator = indicator
    if (currentDescriptor != null && currentIndicator != null) {
      PluginModelFacade.removeProgress(currentDescriptor, currentIndicator)
    }
    setReadOnlyProgress(null)
    hideProgress()

    showComponent = null
    plugin = null
    updateDescriptor = null
    installedDescriptorForMarketplace = null
    Disposer.dispose(tabsDisposable)
    coroutineScope.cancel()
  }

  fun setPlugin(pluginDescriptor: IdeaPluginDescriptor?) {
    if (pluginDescriptor != null) {
      this.plugin = PluginUiModelAdapter(pluginDescriptor)
    }
  }

  fun setPlugin(model: PluginUiModel?) {
    if (model != null) {
      this.plugin = model
    }
  }

  fun isShowingPlugin(pluginId: PluginId): Boolean = plugin?.pluginId == pluginId || descriptorForActions?.pluginId == pluginId

  override fun create(key: Int): JComponent {
    if (key == 0) {
      return rootPanel!!
    }

    if (key == 1) {
      var emptyPanel = emptyPanel
      if (emptyPanel == null) {
        emptyPanel = JBPanelWithEmptyText()
        this.emptyPanel = emptyPanel
        emptyPanel.border = CustomLineBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, JBUI.insetsTop(1))
        emptyPanel.isOpaque = true
        emptyPanel.background = PluginManagerConfigurable.MAIN_BG_COLOR
        loadingIcon.isOpaque = true
        loadingIcon.setPaintPassiveIcon(false)
        emptyPanel.add(loadingIcon)
      }
      return emptyPanel
    }
    return super.create(key)
  }

  private fun createPluginPanel() {
    createTabsContentPanel()

    rootPanel = OpaquePanel(BorderLayout())
    controlledByOrgNotification = createNotificationPanel(
      AllIcons.General.Warning,
      IdeBundle.message("plugins.configurable.not.allowed"))
    platformIncompatibleNotification = createNotificationPanel(
      AllIcons.General.Information,
      IdeBundle.message("plugins.configurable.plugin.unavailable.for.platform", OS.CURRENT))

    val feedbackDialogProvider = PlatformFeedbackDialogs.getInstance()
    uninstallFeedbackNotification = createFeedbackNotificationPanel { pluginId: String, pluginName: String, project: Project? ->
      feedbackDialogProvider.getUninstallFeedbackDialog(pluginId, pluginName, project)
    }
    disableFeedbackNotification = createFeedbackNotificationPanel { pluginId: String, pluginName: String, project: Project? ->
      feedbackDialogProvider.getDisableFeedbackDialog(pluginId, pluginName, project)
    }
    rootPanel!!.add(panel!!, BorderLayout.CENTER)
  }

  private fun createTabsContentPanel() {
    panel = OpaquePanel(BorderLayout(), PluginManagerConfigurable.MAIN_BG_COLOR)

    val topPanel = OpaquePanel(vertical(8, horGrow = ListLayout.GrowPolicy.NO_GROW), PluginManagerConfigurable.MAIN_BG_COLOR)
    topPanel.border = createMainBorder(layout.contentHorizontalInset, layout.actionRowOutset)
    panel!!.add(topPanel, BorderLayout.NORTH)

    val rowInset = layout.actionRowOutset
    val headerRows = if (rowInset > 0) createInsetRowsPanel(rowInset).also { topPanel.add(it) } else topPanel

    headerRows.add(TagPanel(searchListener, useBadgeTags).also { tagPanel = it })
    headerRows.add(nameComponent)

    val linkPanel = NonOpaquePanel(HorizontalLayout(JBUI.scale(12)))
    headerRows.add(linkPanel)
    author = LinkPanel(linkPanel, false, false, null, null)
    homePage = LinkPanel(linkPanel, false)

    topPanel.add(nameAndButtons)
    val followingRows = if (rowInset > 0) createInsetRowsPanel(rowInset).also {
      topPanel.add(it, ListLayout.GrowPolicy.GROW)
    } else topPanel

    followingRows.add(mySuggestedIdeBanner, ListLayout.GrowPolicy.GROW)

    val suggestedFeaturesComponent = SuggestedComponent()
    suggestedFeatures = suggestedFeaturesComponent
    followingRows.add(suggestedFeaturesComponent, ListLayout.GrowPolicy.GROW)

    val unknownUpdateSourceWarning = UpdateSourceBanner.createUnknownPluginUpdateSourceWarning {
      val popup = createUpdateSourcesPopup(myPluginUpdateSource!!) {
        updateSourceInitializedBanner?.isVisible = true
        tabbedPane?.selectedIndex = 3 //Additional Info tab
      }
      val banner = unknownUpdateSourceBanner
      if (banner != null) {
        popup.showUnderneathOf(banner)
      }
    }
    unknownUpdateSourceBanner = unknownUpdateSourceWarning
    followingRows.add(unknownUpdateSourceWarning, ListLayout.GrowPolicy.GROW)

    val successBanner = UpdateSourceBanner.createSuccessfullyUpdateSourceSetting()
    updateSourceInitializedBanner = successBanner
    followingRows.add(successBanner, ListLayout.GrowPolicy.GROW)

    additionalTextLabel.foreground = ListPluginComponent.GRAY_COLOR
    additionalTextLabel.isVisible = false

    val versionLabel = JBLabel().setCopyable(true).also { myVersion1 = it }
    val versionPanel = VersionPanel(versionLabel)
    versionPanel.add(versionLabel)
    versionPanel.add(additionalTextLabel)
    nameAndButtons!!.add(versionPanel)

    createButtons()
    nameAndButtons!!.setProgressDisabledButton((if (isMarketplace) installButton?.getComponent() else if (pluginManagerCustomizer != null && updateDescriptor == null) gearButton else updateButton)!!)

    followingRows.add(ErrorComponent().also {
      errorComponent = it
      it.isVisible = false
    }, ListLayout.GrowPolicy.GROW)
    followingRows.add(licensePanel)
    licensePanel.border = JBUI.Borders.emptyBottom(5)
    followingRows.add(customLicensePanel)
    customLicensePanel.border = JBUI.Borders.emptyBottom(5)

    if (unavailableWithoutSubscriptionBanner != null) {
      followingRows.add(unavailableWithoutSubscriptionBanner, ListLayout.GrowPolicy.GROW)
      unavailableWithoutSubscriptionBanner.isVisible = false
    }
    if (partiallyAvailableBanner != null) {
      followingRows.add(partiallyAvailableBanner, ListLayout.GrowPolicy.GROW)
      partiallyAvailableBanner.isVisible = false
    }

    createTabs(panel!!)
  }

  private fun createFeedbackNotificationPanel(
    createDialogWrapperFunction: (String, String, Project?) -> DialogWrapper?,
  ): BorderLayoutPanel {
    val panel = createBaseNotificationPanel()

    val action = HyperlinkEventAction { e ->
      val plugin = plugin ?: return@HyperlinkEventAction

      if (e.description == "showFeedback") {
        val pluginIdString = plugin.pluginId.idString
        val pluginName = plugin.name!!
        val component = e.inputEvent.component
        val project = getProjectForComponent(component)

        val feedbackDialog = createDialogWrapperFunction(pluginIdString, pluginName, project)
        if (feedbackDialog == null) {
          return@HyperlinkEventAction
        }

        val isSent = feedbackDialog.showAndGet()
        if (isSent) {
          sentFeedbackPlugins.add(plugin.pluginId)
          scheduleNotificationsUpdate()
        }
      }
    }
    val label = DslLabel(DslLabelType.LABEL)
    label.maxLineLength = MAX_LINE_LENGTH_WORD_WRAP
    val text: @NlsSafe String = "<span>Foo</span>"
    label.text = text
    label.minimumSize = label.preferredSize
    label.text = IdeBundle.message("plugins.configurable.plugin.feedback")
    label.action = action

    panel.addToCenter(label)
    return panel
  }

  private fun scheduleNotificationsUpdate() {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(this).asContextElement()) {
      notificationsUpdateSemaphore.withPermit {
        updateNotifications()
      }
    }
  }

  private suspend fun updateNotifications() {
    val rootPanel = rootPanel!!
    rootPanel.remove(controlledByOrgNotification)
    rootPanel.remove(platformIncompatibleNotification)
    rootPanel.remove(uninstallFeedbackNotification)
    rootPanel.remove(disableFeedbackNotification)

    if (!isPluginAvailable) {
      if (!isPluginCompatible) {
        rootPanel.add(platformIncompatibleNotification!!, BorderLayout.NORTH)
      }
      else {
        rootPanel.add(controlledByOrgNotification!!, BorderLayout.NORTH)
      }
    }

    val plugin = plugin
    if (plugin != null && !sentFeedbackPlugins.contains(plugin.pluginId)) {
      val foundPlugin = withContext(Dispatchers.IO) { UiPluginManager.getInstance().findPlugin(plugin.pluginId) }
      if (foundPlugin != null && pluginModel.isUninstalled(foundPlugin.pluginId)) {
        rootPanel.add(uninstallFeedbackNotification!!, BorderLayout.NORTH)
      }
      else {
        val disabledInDiff = withContext(Dispatchers.IO) { pluginModel.isDisabledInDiff(plugin) }
        if (disabledInDiff) {
          rootPanel.add(disableFeedbackNotification!!, BorderLayout.NORTH)
        }
      }
    }
  }

  private fun createEnableDisableAction(action: PluginEnableDisableAction): SelectionBasedPluginModelAction.EnableDisableAction<PluginDetailsPageComponent> {
    return SelectionBasedPluginModelAction.EnableDisableAction(
      object : PluginModelFacade(pluginModel.getModel()) {
        override fun getState(model: PluginUiModel): PluginEnabledState {
          if (model.pluginId == plugin?.pluginId && showComponent?.isNotFreeInFreeMode() == true) {
            return PluginEnabledState.DISABLED
          }
          return super.getState(model)
        }
      },
      action,
      false,
      java.util.List.of(this),
      { it.descriptorForActions },
      { scheduleNotificationsUpdate() },
    )
  }

  private fun createButtons() {
    val nameAndButtons = nameAndButtons!!
    nameAndButtons.addButtonComponent(RestartButton(pluginModel, useSecondaryButtons).also { restartButton = it })

    nameAndButtons.addButtonComponent(UpdateButton(useSecondaryButtons).also { updateButton = it })
    updateButton!!.addActionListener {
      updatePlugin()
    }

    nameAndButtons.addButtonComponent(createInstallButton().also { installButton = it }.getComponent())

    enableDisableController = SelectionBasedPluginModelAction.createOptionButton(
      { action -> this.createEnableDisableAction(action) },
      createUninstallAction())
    nameAndButtons.addButtonComponent(enableDisableController!!.button.also { gearButton = it })
    nameAndButtons.addButtonComponent(enableDisableController!!.bundledButton.also { myEnableDisableButton = it })
    nameAndButtons.addButtonComponent(enableDisableController!!.uninstallButton.also { myUninstallButton = it })

    val autoUpdateEnabledProvider = pluginsAutoUpdateEnabledProvider
    if (pluginModel.isPluginUpdateExclusionSupported() && autoUpdateEnabledProvider != null) {
      val updateButton = PluginUpdateModeButton(
        pluginIdProvider = { plugin?.pluginId },
        pluginModel = pluginModel,
        coroutineScope = coroutineScope,
        pluginsAutoUpdateEnabledProvider = autoUpdateEnabledProvider,
      )
      updateModeButton = updateButton
      nameAndButtons.addButtonComponent(updateButton)
    }

    for (component in nameAndButtons.buttonComponents) {
      component.background = PluginManagerConfigurable.MAIN_BG_COLOR
    }

    try {
      customizer.processPluginNameAndButtonsComponent(nameAndButtons)
    }
    catch (e: Throwable) {
      LOG.error("Error during PluginDetailsPage customization", e)
    }
  }

  fun setOnlyUpdateMode() {
    nameAndButtons!!.removeButtons()
    emptyPanel!!.border = JBUI.Borders.empty()
  }

  private fun updatePlugin() {
    val operation = capturePluginDetailsUpdateOperation(
      descriptorForActions,
      updateDescriptor,
      operationUi,
      updateButton ?: return,
    ) ?: return
    PluginModelAsyncOperationsExecutor.updatePlugin(
      operationLauncher,
      pluginModel,
      operation.plugin,
      operation.updateDescriptor,
      pluginManagerCustomizer,
      operation.operationUi,
      operation.updateDescriptor,
    )
  }

  private fun createScrollPane(component: JComponent): JBScrollPane {
    val scrollPane = JBScrollPane(component)
    scrollPane.verticalScrollBar.background = PluginManagerConfigurable.MAIN_BG_COLOR
    scrollPane.border = JBUI.Borders.empty()
    scrollPanes.add(scrollPane)
    return scrollPane
  }

  private fun createHtmlImageViewHandler(): Consumer<View> {
    return Consumer { view: View ->
      val width = view.getPreferredSpan(View.X_AXIS)
      if (width < 0 || width > bottomScrollPane.width) {
        bottomScrollPane.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_ALWAYS
      }
    }
  }

  private suspend fun customizeInstallButton() {
    val pluginToInstall = plugin ?: return
    if (gearButton!!.isEnabled) {
      installButton?.setVisible(false)
      return
    }
    val modalityState = ModalityState.stateForComponent(installButton!!.getComponent())
    val customizationModel = pluginManagerCustomizer?.getInstallButonCustomizationModel(pluginModel, pluginToInstall, modalityState)
                             ?: return
    if (!isCurrentPlugin(pluginToInstall)) return
    val installOptionButton = installButton as? InstallOptionButton ?: return
    installOptionButton.setOptions(customizationModel.additionalActions)
    val mainAction = customizationModel.mainAction
    if (mainAction != null) {
      if (customizationModel.isVisible) {
        setInstallAction(installOptionButton, mainAction)
      }
      installOptionButton.setEnabled(customizationModel.isVisible)
      installOptionButton.setTextAndSize(customizationModel.text)
      installOptionButton.isVisible = customizationModel.isVisible
    }
    else {
      setDefaultInstallAction(installOptionButton)
      val text = if (customizationModel.isVisible) null else IdeBundle.message("plugins.configurable.installed")
      installButton?.setEnabled(customizationModel.isVisible, null)
      installOptionButton.setTextAndSize(text)
      installButton?.setVisible(customizationModel.isVisible)
    }

    if (installButton?.isVisible() == true) {
      gearButton?.isVisible = false
    }

  }

  private suspend fun customizeEnableDisableButton() {
    if (pluginManagerCustomizer == null) return
    val uiModel = plugin ?: return
    if (uiModel.isBundled) return
    val component = gearButton ?: return
    val modalityState = ModalityState.stateForComponent(component)
    val customizationModel =
      pluginManagerCustomizer.getDisableButtonCustomizationModel(pluginModel, uiModel, modalityState)
      ?: return
    if (!isCurrentPlugin(uiModel)) return
    enableDisableController?.setOptions(customizationModel.additionalActions)
    val visible = customizationModel.isVisible && customizationModel.text == null
                  && (customizationModel.additionalActions.isNotEmpty() || restartButton?.isVisible != true)
    component.isVisible = visible
    component.isEnabled = visible
    if (restartButton?.isVisible == true && visible) {
      restartButton?.isVisible = false
    }
    if (customizationModel.text != null && restartButton?.isVisible != true) {
      enableDisableController?.setText(customizationModel.text)
      gearButton?.isVisible = true
      gearButton?.isEnabled = false
    }
    else {
      enableDisableController?.update()
    }
  }

  private fun updateAdditionalText() {
    val visible = customizationStrategy.isAdditionalTextVisible(plugin!!, isMarketplace)
    additionalTextLabel.isVisible = visible
    if (!visible) {
      return
    }
    val additionalText = customizationStrategy.getAdditionalText(plugin!!)
    if (additionalText != null) {
      additionalTextLabel.text = additionalText
    }
    additionalTextLabel.isVisible = additionalText != null
  }

  private fun createTabs(parent: JPanel) {
    val pane = if (layout.singleRowTabs) {
      createIntelliJTabs()
    }
    else {
      createSwingTabs()
    }
    parent.add(pane.component)
    tabbedPane = pane

    createDescriptionTab(pane)
    createChangeNotesTab(pane)
    createReviewTab(pane)
    createAdditionalInfoTab(pane)
  }

  private fun createSwingTabs(): PluginDetailsTabs {
    val pane: JBTabbedPane = object : JBTabbedPane() {
      override fun setUI(ui: TabbedPaneUI) {
        putClientProperty("TabbedPane.hoverColor", ListPluginComponent.HOVER_COLOR)

        val contentOpaque = UIManager.getBoolean("TabbedPane.contentOpaque")
        val defaults = UIManager.getDefaults()
        val tabAreaInsets = defaults["TabbedPane.tabAreaInsets"]
        val tabStripLeftInset = this@PluginDetailsPageComponent.layout.tabStripLeftInset
        UIManager.getDefaults()["TabbedPane.contentOpaque"] = false
        if (tabStripLeftInset > 0) {
          val insets = tabAreaInsets as? Insets ?: JBUI.emptyInsets()
          val left = insets.left + JBUI.scale(tabStripLeftInset)
          defaults["TabbedPane.tabAreaInsets"] = if (insets is UIResource) {
            InsetsUIResource(insets.top, left, insets.bottom, insets.right)
          }
          else {
            @Suppress("UseDPIAwareInsets") // values are already scaled
            Insets(insets.top, left, insets.bottom, insets.right)
          }
        }
        try {
          super.setUI(ui)
        }
        finally {
          defaults["TabbedPane.contentOpaque"] = contentOpaque
          if (tabStripLeftInset > 0) {
            if (tabAreaInsets == null) {
              defaults.remove("TabbedPane.tabAreaInsets")
            }
            else {
              defaults["TabbedPane.tabAreaInsets"] = tabAreaInsets
            }
          }
        }
        setTabContainerBorder(this)
      }
    }
    pane.isOpaque = false
    pane.border = JBUI.Borders.emptyTop(6)
    pane.background = PluginManagerConfigurable.MAIN_BG_COLOR
    return SwingPluginDetailsTabs(pane)
  }

  private fun createIntelliJTabs(): PluginDetailsTabs {
    val tabs = JBTabsFactory.createTabs(null, tabsDisposable)
    tabs.presentation.apply {
      setSingleRow(true)
      setFirstTabOffset(JBUI.scale(layout.tabStripLeftInset))
      setPaintFocus(true)
      setUiDecorator(object : UiDecorator {
        override fun getDecoration() = UiDecorator.UiDecoration(labelInsets = JBUI.insets(10, 8))
      })
      showBorder = true
    }
    tabs.component.background = PluginManagerConfigurable.MAIN_BG_COLOR
    val wrapper = NonOpaquePanel(BorderLayout()).apply {
      border = JBUI.Borders.emptyTop(6)
      add(tabs.component)
    }
    return IntelliJPluginDetailsTabs(tabs, wrapper)
  }

  private fun createDescriptionTab(pane: PluginDetailsTabs) {
    descriptionComponent = createDescriptionComponent(createHtmlImageViewHandler())

    val imagesComponent = PluginImagesComponent()
    myImagesComponent = imagesComponent
    myImagesComponent!!.border = JBUI.Borders.emptyRight(layout.overviewImagesRightInset)

    val parent: JPanel = OpaquePanel(BorderLayout(), PluginManagerConfigurable.MAIN_BG_COLOR)
    parent.border = JBUI.Borders.empty(16, 16, 0, layout.overviewRightInset)
    parent.add(imagesComponent, BorderLayout.NORTH)
    parent.add(descriptionComponent)

    pane.addTab(
      IdeBundle.message("plugins.configurable.overview.tab.name"),
      createScrollPane(parent).also { bottomScrollPane = it },
    )
    myImagesComponent!!.setParent(bottomScrollPane.viewport)
    if (bottomScrollPane.verticalScrollBarNeedsSpace()) {
      bottomScrollPane.verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS
    }
  }

  private fun createChangeNotesTab(pane: PluginDetailsTabs) {
    val changeNotes = createDescriptionComponent(null)
    changeNotesPanel = ChangeNotes { text ->
      if (text != null) {
        changeNotes.text = XmlStringUtil.wrapInHtml(text)
        if (changeNotes.caret != null) {
          changeNotes.caretPosition = 0
        }
      }
      changeNotes.isVisible = text != null
    }
    val parent = JBPanelWithEmptyText(BorderLayout())
    parent.isOpaque = true
    parent.background = PluginManagerConfigurable.MAIN_BG_COLOR
    parent.border = layout.tabContentHorizontalInset?.let { JBUI.Borders.empty(0, it, 0, it) }
                    ?: JBUI.Borders.emptyLeft(12)
    parent.add(changeNotes)
    myChangeNotesEmptyState = parent
    pane.addTab(IdeBundle.message("plugins.configurable.whats.new.tab.name"), createScrollPane(parent))
  }

  private fun createReviewTab(pane: PluginDetailsTabs) {
    val topPanel: JPanel = Wrapper(BorderLayout(0, JBUI.scale(5)))
    topPanel.border = JBUI.Borders.empty(16, 16, 12, 16)

    val newReviewLink = LinkPanel(topPanel, true, false, null, BorderLayout.WEST)
    newReviewLink.showWithBrowseUrl(IdeBundle.message("plugins.new.review.action"), false) {
      val pluginUiModel = plugin!!
      val installedPlugin = if (isMarketplace) installedDescriptorForMarketplace else installedPluginMarketplaceNode
      getPluginWriteReviewUrl(pluginUiModel.pluginId, installedPlugin?.version)
    }

    val notePanel: JPanel = Wrapper(
      horizontal(JBUI.scale(5), ListLayout.Alignment.CENTER, ListLayout.GrowPolicy.NO_GROW))
    val noteLink = LinkPanel(notePanel, true, true, null, null)
    noteLink.showWithBrowseUrl(IdeBundle.message("plugins.review.note"), IdeBundle.message("plugins.review.note.link"), false
    ) { getPluginReviewNoteUrl() }
    topPanel.add(notePanel, BorderLayout.SOUTH)

    val reviewsPanel: JPanel = OpaquePanel(BorderLayout(), PluginManagerConfigurable.MAIN_BG_COLOR)
    reviewsPanel.add(topPanel, BorderLayout.NORTH)

    reviewPanel = ReviewCommentListContainer()
    reviewsPanel.add(reviewPanel)

    reviewNextPageButton = JButton(IdeBundle.message("plugins.review.panel.next.page.button"))
    reviewNextPageButton!!.isOpaque = false
    val nextPageButton = reviewNextPageButton
    reviewsPanel.add(Wrapper(FlowLayout(), reviewNextPageButton), BorderLayout.SOUTH)

    nextPageButton?.addActionListener { _: ActionEvent? ->
      val component = showComponent ?: return@addActionListener
      coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(component).asContextElement()) {

        nextPageButton.icon = AnimatedIcon.Default.INSTANCE
        nextPageButton.isEnabled = false

        val installedModel = installedPluginMarketplaceNode
        val node = installedModel ?: component.getPluginModel()
        val reviewComments = node.reviewComments!!
        val page = reviewComments.getNextPage()
        val items = withContext(Dispatchers.IO) { UiPluginManager.getInstance().loadPluginReviews(node.pluginId, page) }

        if (items == null || showComponent != component) return@launch

        val updatedReviewComments = ReviewsPageContainer.withNextPage(reviewComments, items)
        node.reviewComments = updatedReviewComments

        if (items.isNotEmpty()) {
          val reviewPanel = reviewPanel ?: return@launch
          reviewPanel.addComments(items)
          reviewPanel.fullRepaint()
        }

        nextPageButton.icon = null
        nextPageButton.isEnabled = true
        nextPageButton.isVisible = updatedReviewComments.hasNextPage
      }
    }

    pane.addTab(IdeBundle.message("plugins.configurable.reviews.tab.name"), createScrollPane(reviewsPanel))
  }

  private fun createAdditionalInfoTab(pane: PluginDetailsTabs) {
    val infoPanel: JPanel = OpaquePanel(vertical(16, horGrow = ListLayout.GrowPolicy.NO_GROW), PluginManagerConfigurable.MAIN_BG_COLOR)
    val horizontalInset = layout.tabContentHorizontalInset
    infoPanel.border = if (horizontalInset == null) {
      JBUI.Borders.empty(16, 12, 0, 0)
    }
    else {
      JBUI.Borders.empty(16, horizontalInset, 0, horizontalInset)
    }

    documentationUrl = LinkPanel(infoPanel, false)
    bugtrackerUrl = LinkPanel(infoPanel, false)
    forumUrl = LinkPanel(infoPanel, false)
    sourceCodeUrl = LinkPanel(infoPanel, false)
    licenseUrl = LinkPanel(infoPanel, false)
    pluginReportUrl = LinkPanel(infoPanel, false)

    fun addLabel(): JLabel {
      val label = JLabel()
      label.foreground = ListPluginComponent.GRAY_COLOR
      infoPanel.add(label)
      return label
    }

    infoPanel.add(VendorInfoPanel().also { vendorInfoPanel = it })
    rating = addLabel()
    downloads = addLabel()
    myVersion2 = addLabel()
    date = addLabel()
    mySize = addLabel()
    myPluginId = addLabel()
    initializePluginSourceIdDropDownLink(infoPanel)
    infoPanel.add(createRequiredPluginsComponent().also { requiredPlugins = it }, ListLayout.GrowPolicy.GROW)

    if (isMarketplace && ApplicationManager.getApplication().isInternal) {
      infoPanel.add(JLabel().also { customRepoForDebug = it })
      customRepoForDebug!!.foreground = ListPluginComponent.GRAY_COLOR
    }

    pane.addTab(IdeBundle.message("plugins.configurable.additional.info.tab.name"), createScrollPane(infoPanel))
  }

  private fun initializePluginSourceIdDropDownLink(infoPanel: JPanel) {
    val dropDownLink = object : DropDownLink<PluginUpdateSource?>(null, { link -> createUpdateSourcesPopup(link) }) {
      override fun itemToString(item: PluginUpdateSource?): String {
        return item.getShortenedPresentableNameForLabel()
      }
    }
    dropDownLink.foreground = ListPluginComponent.GRAY_COLOR
    val dropDownLinkPanel = OpaquePanel(horizontal(JBUI.scale(5)), PluginManagerConfigurable.MAIN_BG_COLOR)

    val label = JLabel(IdeBundle.message("plugin.update.source.settings.label"))
    label.foreground = ListPluginComponent.GRAY_COLOR
    dropDownLinkPanel.add(label)
    dropDownLinkPanel.add(dropDownLink)

    infoPanel.add(dropDownLinkPanel)
    myPluginUpdateSourcePanel = dropDownLinkPanel
    myPluginUpdateSource = dropDownLink
  }

  private fun PluginUpdateSource?.getShortenedPresentableNameForLabel(): @Nls(capitalization = Nls.Capitalization.Sentence) String {
    return StringUtil.shortenTextWithEllipsis(getPresentableName(), 40, 20)
  }

  private fun PluginUpdateSource?.getShortenedPresentableNameForPopup(): @Nls(capitalization = Nls.Capitalization.Sentence) String {
    return StringUtil.shortenTextWithEllipsis(getPresentableName(), 75, 20)
  }

  private fun createUpdateSourcesPopup(link: DropDownLink<PluginUpdateSource?>, onSelectionCallback: () -> Unit = {}): JBPopup {
    val builder = JBPopupFactory.getInstance()
      .createPopupChooserBuilder(emptyList<PluginUpdateSource>())
      .setNamerForFiltering {
        it.getPresentableName()
      }
      .setRenderer(listCellRenderer {
        val sourceId = value
        text(sourceId.getShortenedPresentableNameForPopup())
      })
      .setItemChosenCallback { pluginUpdateSource ->
        val pluginId = plugin?.pluginId
        if (pluginId != null) {
          setPluginUpdateSource(pluginUpdateSource, link)
          pluginModel.getModel().updateUiAfterUpdateSourceChange(pluginId, pluginUpdateSource)
          coroutineScope.launch(Dispatchers.IO) {
            pluginModel.setPendingPluginUpdateSourceInSession(pluginId, pluginUpdateSource)
          }
        }
        onSelectionCallback.invoke()
      }

    val popup = builder.createPopup()
    popup.setSize(Dimension(popup.content.preferredSize.width, JBUI.scale(40)))
    val updater = builder.backgroundUpdater
    popup.content.launchOnShow("Plugin update sources loader") {
      updater.paintBusy(true)
      var shouldPack = false
      try {
        val loadedItems = withContext(Dispatchers.IO) {
          UiPluginManager.getInstance().getAllPluginUpdateSources()
            .filter { it.getPresentableName().isNotBlank() }
            .sortedWith { first, second ->
              val priorityDiff = first.semanticPriority.compareTo(second.semanticPriority)
              if (priorityDiff != 0) {
                -1 * priorityDiff
              }
              else {
                first.getPresentableName().compareTo(second.getPresentableName())
              }
            }
        }
        updater.replaceModel(loadedItems)
        shouldPack = true
      }
      finally {
        updater.paintBusy(false)
        if (shouldPack) {
          withContext(Dispatchers.UI) {
            popup.pack(true, true)
          }
        }
      }
    }
    return popup
  }

  fun showPlugins(selection: List<ListPluginComponent?>) {
    showPlugins(selection, readOnlyProgress = null, preparedUpdate = null)
  }

  fun showPlugins(
    selection: List<ListPluginComponent?>,
    readOnlyProgress: PluginProgressState?,
    preparedUpdate: PluginPreparedUpdateState?,
  ) {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(this).asContextElement()) {
      showPluginSemaphore.withPermit {
        val size = selection.size
        showPlugin(if (size == 1) selection[0] else null, size > 1, readOnlyProgress, preparedUpdate)
      }
    }
  }

  fun showPlugin(component: ListPluginComponent?) {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(this).asContextElement()) {
      showPluginSemaphore.withPermit {
        showPlugin(component, false, readOnlyProgress = null, preparedUpdate = null)
      }
    }
  }

  private suspend fun showPlugin(
    component: ListPluginComponent?,
    multiSelection: Boolean,
    readOnlyProgress: PluginProgressState?,
    preparedUpdate: PluginPreparedUpdateState?,
  ) {
    if (showComponent == component &&
        (component == null || updateDescriptor === component.getUpdatePluginDescriptor()) &&
        readOnlyPreparedUpdate == preparedUpdate) {
      setReadOnlyProgress(readOnlyProgress)
      updateExpectedExplanations(component?.getExpectedExplanations().orEmpty())
      return
    }
    updateLoadingProblems(emptyList(), emptyList())
    setReadOnlyProgress(null)
    if (readOnlyPreparedUpdate != null && preparedUpdate == null) {
      updateButton?.apply {
        text = IdeBundle.message("plugins.configurable.update.button")
        isEnabled = true
      }
    }
    readOnlyPreparedUpdate = preparedUpdate
    showComponent = component

    if (indicator != null) {
      PluginModelFacade.removeProgress(descriptorForActions!!, indicator!!)
      hideProgress()
      finishInstall(false, false)
    }

    if (component == null) {
      installedDescriptorForMarketplace = null
      updateDescriptor = installedDescriptorForMarketplace
      plugin = updateDescriptor
      select(1, true)
      setEmptyState(if (multiSelection) EmptyState.MULTI_SELECT else EmptyState.NONE_SELECTED)
    }
    else {
      var syncLoading = true
      val pluginUiModel = component.getPluginModel()
      if (pluginUiModel.isFromMarketplace) {
        if (!pluginUiModel.detailsLoaded) {
          syncLoading = false
          doLoad(component) {
            val loadedModel = loadPluginDetails(pluginUiModel)
            if (loadedModel != null) {
              coroutineContext.ensureActive()
              loadAllPluginDetails(pluginUiModel, loadedModel)
              component.setPluginModel(loadedModel)
            }
          }
        }
        else if (!pluginUiModel.isConverted &&
                 (pluginUiModel.screenShots == null || pluginUiModel.reviewComments == null || pluginUiModel.dependencyNames == null)) {
          syncLoading = false
          doLoad(component) {
            if (pluginUiModel.screenShots == null && pluginUiModel.externalPluginIdForScreenShots != null) {
              val metadata = UiPluginManager.getInstance().loadPluginMetadata(pluginUiModel.externalPluginIdForScreenShots!!)
              if (metadata != null) {
                if (metadata.screenshots != null) {
                  pluginUiModel.screenShots = metadata.screenshots
                }
                metadata.toPluginUiModel(pluginUiModel)
              }
            }

            if (pluginUiModel.reviewComments == null) {
              coroutineContext.ensureActive()
              loadReviews(pluginUiModel)
            }
            if (pluginUiModel.dependencyNames == null) {
              coroutineContext.ensureActive()
              loadDependencyNames(pluginUiModel)
            }
          }
        }
        else if (!pluginUiModel.isConverted && !isMarketplace) {
          component.setInstalledPluginMarketplaceModel(pluginUiModel)
        }
      }
      else if (!pluginUiModel.isBundled && component.getInstalledPluginMarketplaceModel() == null) {
        syncLoading = false
        doLoad(component) {
          val lastUpdateModel = UiPluginManager.getInstance().getLastCompatiblePluginUpdateModel(component.getPluginModel().pluginId)
                                ?: return@doLoad

          coroutineContext.ensureActive()
          val update = UiPluginManager.getInstance().getLastCompatiblePluginUpdate(setOf(component.getPluginModel().pluginId), false)
          if (!update.isEmpty()) {
            val compatibleUpdate = update[0]
            lastUpdateModel.externalPluginId = compatibleUpdate.externalPluginId
            lastUpdateModel.externalUpdateId = compatibleUpdate.externalUpdateId
          }

          coroutineContext.ensureActive()

          val fullNode = loadPluginDetails(lastUpdateModel)
          if (fullNode != null) {
            loadAllPluginDetails(lastUpdateModel, fullNode)
            component.setInstalledPluginMarketplaceModel(fullNode)
          }
        }
      }

      if (syncLoading) {
        showPluginImpl(component.getPluginModel(), component.getUpdatePluginDescriptor())
        pluginCardOpened(component.getPluginModel().getDescriptor(), component.getGroup())
      }
    }
    setReadOnlyProgress(readOnlyProgress)
  }

  private fun doLoad(component: ListPluginComponent, task: suspend () -> Unit) {
    startLoading()
    val loadStart = TimeSource.Monotonic.markNow()
    val modalityState = ModalityState.stateForComponent(component)
    coroutineScope.launch(limitedDispatcher) {
      task()
      withContext(Dispatchers.EDT + modalityState.asContextElement()) {
        if (showComponent == component) {
          stopLoading()
          showPluginImpl(component.getPluginModel(), component.getUpdatePluginDescriptor())
          pluginCardOpened(component.getPluginModel().getDescriptor(), component.getGroup())
        }
        tracker.measure(PluginManagerUiMetric.PLUGIN_CARD_LOAD, loadStart)
      }
    }
  }

  suspend fun showPluginImpl(pluginUiModel: PluginUiModel, updateDescriptor: PluginUiModel?) {
    if (detached) return
    plugin = pluginUiModel
    this.updateDescriptor = if (updateDescriptor != null && updateDescriptor.canBeEnabled) updateDescriptor else null
    isPluginCompatible = !pluginUiModel.isIncompatibleWithCurrentPlatform
    isPluginAvailable = isPluginCompatible && updateDescriptor?.canBeEnabled ?: true
    if (isMarketplace) {
      val installedDescriptor = withContext(Dispatchers.IO) {
        UiPluginManager.getInstance().findPlugin(pluginUiModel.pluginId)
      }
      if (!isCurrentPlugin(pluginUiModel)) return
      installedDescriptorForMarketplace = installedDescriptor
      nameAndButtons!!.setProgressDisabledButton((if (this.updateDescriptor == null) installButton?.getComponent() else updateButton)!!)
    }
    if (!isCurrentPlugin(pluginUiModel)) return

    withContext(Dispatchers.EDT + ModalityState.stateForComponent(this).asContextElement()) {
      if (!isCurrentPlugin(pluginUiModel)) return@withContext
      showPlugin(pluginUiModel)
    }
    if (!isCurrentPlugin(pluginUiModel)) return

    select(0, true)

    val suggestedCommercialIde: String? = plugin!!.suggestedCommercialIde

    if (suggestedCommercialIde != null) {
      installButton!!.setVisible(false)
    }

    plugin?.run {
      try {
        customizer.processShowPlugin(this.getDescriptor())
      }
      catch (e: Exception) {
        LOG.error("Error during processShowPlugin() customization", e)
      }
    }

    mySuggestedIdeBanner.suggestIde(suggestedCommercialIde, plugin!!.pluginId)
    if (!this@PluginDetailsPageComponent.pluginModel.isPluginInstallingOrUpdating(pluginUiModel)) {
      applyCustomization()
    }
    if (!isCurrentPlugin(pluginUiModel)) return
    applyReadOnlyPreparedUpdate()
  }

  private enum class EmptyState {
    NONE_SELECTED,
    MULTI_SELECT,
    PROGRESS
  }

  private fun setEmptyState(emptyState: EmptyState) {
    val text = emptyPanel!!.emptyText
    text.clear()
    loadingIcon.isVisible = false
    loadingIcon.suspend()
    when (emptyState) {
      EmptyState.MULTI_SELECT -> {
        text.setText(IdeBundle.message("plugins.configurable.several.plugins"))
        text.appendSecondaryText(IdeBundle.message("plugins.configurable.one.plugin.details"), StatusText.DEFAULT_ATTRIBUTES, null)
      }
      EmptyState.NONE_SELECTED -> text.setText(IdeBundle.message("plugins.configurable.plugin.details"))
      EmptyState.PROGRESS -> {
        loadingIcon.isVisible = true
        loadingIcon.resume()
      }
    }
  }

  private suspend fun showPlugin(pluginModel: PluginUiModel) {
    if (!isCurrentPlugin(pluginModel)) return
    val text: @NlsSafe String = HtmlChunk.html().children(HtmlChunk.span().children(HtmlChunk.text(pluginModel.name ?: ""))).toString()
    nameComponent.text = text
    nameComponent.foreground = null
    scheduleNotificationsUpdate()
    updateIcon()

    updateExpectedExplanations(showComponent?.getExpectedExplanations().orEmpty())

    updateButtons()
    if (!isCurrentPlugin(pluginModel)) return
    applyReadOnlyPreparedUpdate()

    val descriptorForActions = descriptorForActions!!
    var version = descriptorForActions.version
    updateDescriptor?.run {
      version = NewUiUtil.getUpdateVersionText(descriptorForActions.version, updateDescriptor!!.version)
    }

    val isVersion = !Strings.isEmptyOrSpaces(version)

    this.version?.apply {
      this.text = version
      this.isVisible = isVersion

      val versionSizeLabel = versionSize!!
      versionSizeLabel.text = version
      this.preferredSize = Dimension(versionSizeLabel.preferredSize.width + scale(4), versionSizeLabel.preferredSize.height)
    }

    myVersion1?.apply {
      ListPluginComponent.setVersionLabelState(this, version, descriptorForActions.isBundledUpdate)
      this.isVisible = isVersion
    }

    myVersion2?.apply {
      this.text = IdeBundle.message("plugins.configurable.version.0", version)
      this.isVisible = isVersion
    }

    myPluginId?.apply {
      this.text = IdeBundle.message("plugins.configurable.additional.info.plugin.id.label", pluginModel.pluginId)
    }

    refreshPluginUpdateSourceUI()
    if (!isCurrentPlugin(pluginModel)) return

    val tags = pluginModel.calculateTags(this@PluginDetailsPageComponent.pluginModel.getModel().sessionId)

    tagPanel!!.setTags(tags)

    if (isMarketplace) {
      showMarketplaceData(pluginModel)
      updateMarketplaceTabsVisible(show = pluginModel.isFromMarketplace && !pluginModel.isConverted)
    }
    else {
      val node = installedPluginMarketplaceNode
      updateMarketplaceTabsVisible(node != null)
      showMarketplaceData(node)
      updateEnabledForProject()
    }

    @Suppress("HardCodedStringLiteral")
    val vendor = if (pluginModel.isBundled) null else pluginModel.vendor?.trim()
    @Suppress("HardCodedStringLiteral")
    val organization = if (pluginModel.isBundled) null else pluginModel.organization?.trim()
    if (!organization.isNullOrBlank()) {
      author!!.show(organization) {
        searchListener.linkSelected(
          null,
          SearchWords.VENDOR.value + (if (organization.indexOf(' ') == -1) organization else '\"'.toString() + organization + "\"")
        )
      }
    }
    else if (!vendor.isNullOrBlank()) {
      author!!.show(vendor, null)
    }
    else {
      author!!.hide()
    }

    showLicensePanel()

    val isNotFreeInFreeMode = showComponent?.isNotFreeInFreeMode() == true
    unavailableWithoutSubscriptionBanner?.isVisible = isNotFreeInFreeMode
    partiallyAvailableBanner?.isVisible =
      !isNotFreeInFreeMode && PluginManagerCore.dependsOnUltimateOptionally(showComponent?.getPluginModel()?.getDescriptor())

    val homepage = getPluginHomepage(pluginModel.pluginId)

    if (pluginModel.isBundled && !pluginModel.allowBundledUpdate || !isPluginFromMarketplace || homepage == null) {
      homePage!!.hide()
    }
    else {
      homePage!!.showWithBrowseUrl(
        IdeBundle.message("plugins.configurable.plugin.homepage.link"),
        true
      ) { homepage }
    }

    date?.apply {
      val date = if (descriptorForActions.isFromMarketplace) descriptorForActions.presentableDate() else null
      this.text = IdeBundle.message("plugins.configurable.release.date.0", date)
      this.isVisible = date != null
    }

    suggestedFeatures?.apply {
      var feature: String? = null
      if (isMarketplace && pluginModel.isFromMarketplace) {
        feature = pluginModel.suggestedFeatures.firstOrNull()
      }
      this.setSuggestedText(feature)
    }

    for (scrollPane in scrollPanes) {
      scrollPane.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }

    val description = getDescription()
    if (description != null && description != this.description) {
      this.description = description
      descriptionComponent!!.text = XmlStringUtil.wrapInHtml(description)
      if (descriptionComponent!!.caret != null) {
        descriptionComponent!!.caretPosition = 0
      }
    }
    descriptionComponent!!.isVisible = description != null

    changeNotesPanel!!.show(getChangeNotes())

    myChangeNotesEmptyState?.apply {
      val message = IdeBundle.message("plugins.configurable.notes.empty.text",
                                      StringUtil.defaultIfEmpty(StringUtil.defaultIfEmpty(organization, vendor), IdeBundle.message(
                                        "plugins.configurable.notes.empty.text.default.vendor")))
      this.emptyText.text = message
    }

    myImagesComponent?.apply {
      val node = installedPluginMarketplaceNode
      this.show((node ?: pluginModel))
    }

    withContext(Dispatchers.EDT) {
      IdeEventQueue.getInstance().flushQueue()
      for (scrollPane in scrollPanes) {
        (scrollPane.verticalScrollBar as JBScrollBar).setCurrentValue(0)
      }
    }
    if (!isCurrentPlugin(pluginModel)) return

    if (this@PluginDetailsPageComponent.pluginModel.isPluginInstallingOrUpdating(pluginModel) && indicator == null) {
      applyCustomization()
      if (!isCurrentPlugin(pluginModel)) return
      showInstallProgress(coroutineScope.childScope("Plugin ${pluginModel.pluginId} installation"))
    }
    else {
      fullRepaint()
    }
  }

  private suspend fun refreshPluginUpdateSourceUI() {
    val currentPlugin = plugin
    if (currentPlugin == null) {
      updatePluginUpdateSourceUI(null, true)
      return
    }
    val installationState = withContext(Dispatchers.IO) {
      UiPluginManager.getInstance().getPluginInstallationState(currentPlugin.pluginId)
    }
    if (!isCurrentPlugin(currentPlugin)) return
    if (shouldHidePluginUpdateSourceUI(installationState)) {
      updatePluginUpdateSourceUI(null, true)
      return
    }

    val source = withContext(Dispatchers.IO) {
      pluginModel.getPendingPluginUpdateSource(currentPlugin.pluginId)
    }
    if (!isCurrentPlugin(currentPlugin)) return
    updatePluginUpdateSourceUI(source)
  }

  internal fun updatePluginUpdateSourceUI(
    pluginUpdateSource: PluginUpdateSource?,
    forceHideUpdateSourceUi: Boolean = false,
  ) {
    val currentPlugin = plugin
    if (currentPlugin == null || forceHideUpdateSourceUi || !UiPluginManager.getInstance().isPluginUpdateSourceVisibleInUI()) {
      myPluginUpdateSourcePanel?.isVisible = false
      isUnknownUpdateSourceWarningRequested = false
      unknownUpdateSourceBanner?.isVisible = false
      updateSourceInitializedBanner?.isVisible = false
      return
    }

    setPluginUpdateSource(pluginUpdateSource, myPluginUpdateSource)

    val isPluginUpdateSourceVisible: Boolean = (!isMarketplace && currentPlugin.isUpdateable) || installedDescriptorForMarketplace != null
    myPluginUpdateSourcePanel?.isVisible = isPluginUpdateSourceVisible
    isUnknownUpdateSourceWarningRequested = isPluginUpdateSourceVisible &&
                                            pluginUpdateSource == null &&
                                            UiPluginManager.getInstance().isMissingUpdateSourceWarningEnabled()
    updateUnknownUpdateSourceBanner(pluginModel.isPluginUpdateAllowed(currentPlugin.pluginId))
    updateSourceInitializedBanner?.isVisible = false
  }

  internal fun updateUnknownUpdateSourceBanner(isPluginUpdateAllowed: Boolean) {
    plugin?.pluginId ?: return
    unknownUpdateSourceBanner?.isVisible = isUnknownUpdateSourceWarningRequested &&
                                           isPluginUpdateAllowed
  }

  private fun setPluginUpdateSource(pluginUpdateSource: PluginUpdateSource?, component: DropDownLink<PluginUpdateSource?>?) {
    component?.apply {
      selectedItem = pluginUpdateSource
      text = pluginUpdateSource.getShortenedPresentableNameForLabel()
      setToolTipText(HtmlChunk.text(pluginUpdateSource.getPresentableName()))
      accessibleContext.accessibleName = pluginUpdateSource.getPresentableName()
    }
  }

  private fun showMarketplaceData(model: PluginUiModel?) {
    var rating: String? = null
    var downloads: String? = null
    var size: String? = null
    var requiredPluginNames: Collection<String> = emptyList()

    if (model?.isFromMarketplace == true) {
      rating = model.presentableRating()
      downloads = model.presentableDownloads()
      size = model.presentableSize()

      if (reviewPanel != null) {
        updateReviews(model)
      }

      vendorInfoPanel!!.show(model)

      requiredPluginNames = model.dependencyNames ?: emptyList()

      customRepoForDebug?.apply {
        val customRepo = model.repositoryName
        this.text = "Custom Repository: $customRepo" //NON-NLS
        this.isVisible = customRepo != null
      }
    }
    else {
      vendorInfoPanel!!.show(null)
    }

    updateUrlComponent(forumUrl, "plugins.configurable.forum.url", model?.forumUrl)
    updateUrlComponent(licenseUrl, "plugins.configurable.license.url", model?.licenseUrl)
    updateUrlComponent(bugtrackerUrl, "plugins.configurable.bugtracker.url", model?.bugtrackerUrl)
    updateUrlComponent(documentationUrl, "plugins.configurable.documentation.url", model?.documentationUrl)
    updateUrlComponent(sourceCodeUrl, "plugins.configurable.source.code", model?.sourceCodeUrl)
    updateUrlComponent(pluginReportUrl, "plugins.configurable.report.marketplace.plugin", model?.reportPluginUrl)

    this.rating!!.text = IdeBundle.message("plugins.configurable.rate.0", rating)
    this.rating!!.isVisible = rating != null

    this.downloads!!.text = IdeBundle.message("plugins.configurable.downloads.0", downloads)
    this.downloads!!.isVisible = downloads != null

    mySize!!.text = IdeBundle.message("plugins.configurable.size.0", size)
    mySize!!.isVisible = size != null

    requiredPlugins!!.text = IdeBundle.message("plugins.configurable.required.plugins.0",
                                               requiredPluginNames.joinToString(separator = "\n") { "    • $it" })
    requiredPlugins!!.isVisible = !requiredPluginNames.isEmpty()
  }

  private fun updateMarketplaceTabsVisible(show: Boolean) {
    if (!show) {
      reviewPanel?.apply { this.clear() }
      if (tabbedPane!!.selectedIndex == 2) {
        tabbedPane!!.selectedIndex = 0
      }
    }
    tabbedPane!!.setEnabledAt(2, show) // review
  }

  private val installedPluginMarketplaceNode: PluginUiModel?
    get() = if (showComponent == null) null else showComponent!!.getInstalledPluginMarketplaceModel()

  private fun updateReviews(model: PluginUiModel) {
    val comments = model.reviewComments

    reviewPanel!!.clear()
    if (comments != null) {
      reviewPanel!!.addComments(comments.items)
    }

    reviewNextPageButton!!.icon = null
    reviewNextPageButton!!.isEnabled = true
    reviewNextPageButton!!.isVisible = comments != null && comments.hasNextPage
  }

  private fun createUninstallAction(): UninstallAction<PluginDetailsPageComponent> {
    return UninstallAction(
      operationLauncher,
      pluginModel,
      false,
      operationUi,
      java.util.List.of(this),
      { obj: PluginDetailsPageComponent -> obj.descriptorForActions },
    )
  }

  private val isPluginFromMarketplace: Boolean
    get() {
      checkNotNull(plugin)
      val provider = PluginInfoProvider.getInstance()
      val marketplacePlugins = provider.loadCachedPlugins()
      if (marketplacePlugins != null) {
        return marketplacePlugins.contains(plugin!!.pluginId)
      }

      // will get the marketplace plugins ids next time
      provider.loadPlugins()
      // There are no marketplace plugins in the cache, but we should show the title anyway.
      return true
    }

  private fun showLicensePanel() {
    val descriptor = descriptorForActions ?: return
    val productCode = descriptor.productCode
    val customization = PluginInstallationCustomization.findPluginInstallationCustomization(descriptor.pluginId)
    val customLicense = customization?.createLicensePanel(isMarketplace, updateDescriptor != null)

    customLicensePanel.removeAll()

    if (customLicense != null) {
      customLicensePanel.add(customLicense, BorderLayout.CENTER)
      customLicensePanel.isVisible = customLicense.components.isNotEmpty()
      licensePanel.isVisible = false
      return
    }

    customLicensePanel.isVisible = false
    licensePanel.isVisible = true

    if (descriptor.isBundled || LicensePanel.isEA2Product(productCode)) {
      licensePanel.hideWithChildren()
      return
    }
    if (productCode == null) {
      val update = updateDescriptor
      if (update != null && update.productCode != null &&
          !LicensePanel.isEA2Product(update.productCode) &&
          !LicensePanel.shouldSkipPluginLicenseDescriptionPublishing(update)
      ) {
        licensePanel.showBuyPluginWithText(IdeBundle.message("label.next.plugin.version.is"), true, false,
                                           { update }, true,
                                           true)
      }
      else {
        licensePanel.hideWithChildren()
      }
    }
    else if (isMarketplace) {
      var requiresCommercialIde = false

      val message: String = if (descriptor.isFromMarketplace) {
        val ideProductCode = ApplicationInfoImpl.getShadowInstanceImpl().build.productCode

        val trialPeriod = descriptor.getTrialPeriodByProductCode(ideProductCode)
        val tags = descriptor.tags ?: emptyList()
        val isFreemium = tags.contains(Tags.Freemium.name)
        requiresCommercialIde = descriptor.suggestedCommercialIde != null

        getPaidPluginLicenseText(isFreemium, trialPeriod)
      }
      else {
        IdeBundle.message("label.install.paid.without.trial")
      }

      licensePanel.showBuyPluginWithText(
        message, false, false,
        { descriptor }, false,
        !requiresCommercialIde // if the descriptor requires a commercial IDE, we do not show the trial/price message
      )
    }
    else {
      val instance = LicensingFacade.getInstance()
      if (instance == null) {
        licensePanel.hideWithChildren()
        return
      }

      val stamp = instance.getConfirmationStamp(productCode)
      if (stamp == null) {
        if (ApplicationManager.getApplication().isEAP && System.getProperty("eap.require.license") !in arrayOf("release", "true")) {
          tagPanel!!.setFirstTagTooltip(IdeBundle.message("tooltip.license.not.required.for.eap.version"))
          licensePanel.hideWithChildren()
          return
        }

        if (descriptor.isLicenseOptional) {
          licensePanel.hideWithChildren()
          return // do not show "No License" for Freemium plugins
        }

        licensePanel.setText(IdeBundle.message("label.text.plugin.no.license"), true, false)
      }
      else {
        licensePanel.setTextFromStamp(stamp, instance.getExpirationDate(productCode))
      }

      tagPanel!!.setFirstTagTooltip(licensePanel.message)
      //myLicensePanel.setLink("Manage licenses", () -> { XXX }, false);
      licensePanel.isVisible = true
    }
  }

  suspend fun updateAll() {
    if (plugin != null) {
      if (indicator != null) {
        PluginModelFacade.removeProgress(descriptorForActions!!, indicator!!)
        hideProgress()
        finishInstall(false, false)
      }
      showPluginImpl(plugin!!, updateDescriptor)
    }
  }

  private suspend fun updateButtons() {
    if (!isPluginAvailable) {
      restartButton!!.isVisible = false
      installButton!!.setVisible(false)
      updateButton!!.isVisible = false
      gearButton!!.isVisible = false
      myUninstallButton?.isVisible = false
      myEnableDisableButton!!.isVisible = false
      updateModeButton?.isVisible = false
      return
    }

    val currentPlugin = plugin ?: return
    val pluginState = UiPluginManager.getInstance().getPluginInstallationState(currentPlugin.pluginId)
    if (!isCurrentPlugin(currentPlugin)) return
    val installedWithoutRestart = pluginState.status == PluginStatus.INSTALLED_WITHOUT_RESTART
    if (isMarketplace) {
      val installed = pluginState.status == PluginStatus.INSTALLED_AND_REQUIRED_RESTART
      restartButton!!.isVisible = pluginState.status == PluginStatus.INSTALLED_AND_REQUIRED_RESTART

      installButton!!.setEnabled(!pluginState.fullyInstalled && pluginState.status != PluginStatus.INSTALLED_WITHOUT_RESTART,
                                 IdeBundle.message("plugins.configurable.installed"))
      installButton!!.setVisible(!installed)

      updateButton!!.isVisible = false
      myUninstallButton?.isVisible = false
      if (installed || installedDescriptorForMarketplace == null) {
        gearButton!!.isVisible = false
        myEnableDisableButton!!.isVisible = false
        updateModeButton?.isVisible = false
      }
      else {
        val state = getDeletedState(installedDescriptorForMarketplace!!, pluginState)
        val uninstalled = state[0]
        val uninstalledWithoutRestart = state[1]

        installButton!!.setVisible(false)

        if (uninstalled) {
          if (uninstalledWithoutRestart) {
            restartButton!!.isVisible = false
            installButton!!.setVisible(true)
            installButton!!.setEnabled(false, IdeBundle.message("plugins.configurable.uninstalled"))
          }
          else {
            restartButton!!.isVisible = true
          }
        }

        val bundled = installedDescriptorForMarketplace!!.isBundled
        enableDisableController!!.update()
        gearButton!!.isVisible = !uninstalled && !bundled && showComponent?.isNotFreeInFreeMode() != true
        myUninstallButton?.isVisible =
          !uninstalled && !bundled && showComponent?.isNotFreeInFreeMode() == true && pluginManagerCustomizer == null
        myEnableDisableButton!!.isVisible = bundled
        /** FIXME duplicated with [ListPluginComponent] */
        myEnableDisableButton!!.isEnabled = plugin?.isDisableAllowed != false && showComponent?.isNotFreeInFreeMode() != true
        updateButton!!.isVisible = !uninstalled && isUpdateAvailable() && !installedWithoutRestart
        updateModeButton?.isVisible = !uninstalled
        updateEnableForNameAndIcon()
        updateErrors()
      }
    }
    else {
      installButton!!.setVisible(false)

      val state = getDeletedState(plugin!!, pluginState)
      val uninstalled = state[0]
      val uninstalledWithoutRestart = state[1]

      if (uninstalled) {
        if (uninstalledWithoutRestart) {
          restartButton!!.isVisible = false
          installButton!!.setVisible(true)
          installButton!!.setEnabled(false, IdeBundle.message("plugins.configurable.uninstalled"))
        }
        else {
          restartButton!!.isVisible = true
        }
        updateButton!!.isVisible = false
      }
      else {
        restartButton!!.isVisible = false

        updateEnabledForProject()

        updateButton!!.isVisible = isUpdateAvailable() && !installedWithoutRestart
      }
      enableDisableController?.apply {
        this.update()
      }
      val bundled = plugin!!.isBundled
      gearButton!!.isVisible = !uninstalled && !bundled && showComponent?.isNotFreeInFreeMode() != true
      myEnableDisableButton!!.isVisible = bundled
      /** FIXME duplicated with [ListPluginComponent] */
      myEnableDisableButton!!.isEnabled = plugin?.isDisableAllowed != false && showComponent?.isNotFreeInFreeMode() != true
      myUninstallButton?.isVisible = !uninstalled && !bundled && showComponent?.isNotFreeInFreeMode() == true
      updateModeButton?.isVisible = !uninstalled

      updateEnableForNameAndIcon()
      updateErrors()
    }
  }

  private fun updateIcon() {
    val descriptor = descriptorForActions ?: return
    PluginModelAsyncOperationsExecutor.updateErrors(coroutineScope, pluginModel.getModel().sessionId, descriptor.pluginId) {
      updateIcon(it)
    }
  }

  private fun updateIcon(errors: List<HtmlChunk?>) {
    if (iconLabel == null) {
      return
    }

    val hasErrors = !isMarketplace && !errors.isEmpty()

    val isNotFreeInFreeMode = showComponent?.isNotFreeInFreeMode() == true
    iconLabel!!.isEnabled = isMarketplace || (pluginModel.isEnabled(plugin!!) && !isNotFreeInFreeMode)
    iconLabel!!.icon = pluginModel.getIcon(plugin!!, true, hasErrors, false)
    iconLabel!!.disabledIcon = pluginModel.getIcon(plugin!!, true, hasErrors, true)
  }

  private fun updateErrors() {
    val descriptor = descriptorForActions ?: return
    val component = showComponent
    if (showComponent?.isNotFreeInFreeMode() != true) {
      PluginModelAsyncOperationsExecutor.updateLoadingProblems(coroutineScope, pluginModel.getModel().sessionId, descriptor.pluginId) {
        if (showComponent !== component || descriptorForActions?.pluginId != descriptor.pluginId ||
            showComponent?.isNotFreeInFreeMode() == true) {
          return@updateLoadingProblems
        }
        val errors = MyPluginModel.getErrors(it)
        updateIcon(errors)
        updateLoadingProblems(errors, MyPluginModel.getExpectedExplanations(it))
      }
    }
    else {
      updateLoadingProblems(emptyList(), emptyList())
    }
  }

  internal fun updateExpectedExplanations(explanations: List<@Nls String>) {
    updateLoadingProblems(loadingErrors, explanations)
  }

  private fun updateLoadingProblems(errors: List<HtmlChunk>, explanations: List<@Nls String>) {
    val expected = if (showComponent?.isNotFreeInFreeMode() == true) emptyList() else explanations
    if (loadingErrors == errors && expectedExplanations == expected) return
    loadingErrors = errors.toList()
    expectedExplanations = expected.toList()
    val foreground = ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())
    val messages = expectedExplanations.map { HtmlChunk.div().style("color: $foreground").addText(it) }
    errorComponent?.setErrors(loadingErrors + messages) { this.handleErrors() }
    fullRepaint()
  }

  private fun handleErrors() {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(this).asContextElement()) {
      withContext(Dispatchers.IO) {
        pluginModel.enableRequiredPlugins(descriptorForActions!!)
      }
      updateIcon()
      updateEnabledState()
      fullRepaint()
    }
  }

  fun showProgress(storeIndicator: Boolean, installationScope: CoroutineScope, cancelRunnable: suspend () -> Unit) {
    if (readOnlyIndicator != null) {
      readOnlyIndicator = null
      nameAndButtons?.removeProgressComponent()
    }
    indicator = OneLineProgressIndicatorWithAsyncCallback(installationScope, false, cancelRunnable)
    nameAndButtons!!.setProgressComponent(null, indicator!!.createBaselineWrapper())
    if (storeIndicator) {
      PluginModelFacade.addProgress(descriptorForActions!!, indicator!!)
    }

    fullRepaint()
  }

  fun showInstallProgress(installationScope: CoroutineScope) {
    showProgress(true, installationScope) {
      pluginModel.finishInstall(descriptorForActions!!,
                                null,
                                false,
                                false,
                                true,
                                Collections.emptyMap())
    }
  }

  fun showUninstallProgress(installationScope: CoroutineScope) {
    showProgress(false, installationScope) {
      hideProgress()
    }
  }

  private fun fullRepaint() {
    doLayout()
    revalidate()
    repaint()
  }

  private suspend fun applyCustomization() {
    val currentPlugin = plugin ?: return
    if (pluginManagerCustomizer == null) return
    customizeEnableDisableButton()
    if (!isCurrentPlugin(currentPlugin)) return
    customizeInstallButton()
    if (!isCurrentPlugin(currentPlugin)) return
    updateAdditionalText()
    if (updateDescriptor != null) {
      nameAndButtons!!.setProgressDisabledButton(updateButton!!)
    }
    else {
      if (installButton!!.isVisible()) {
        nameAndButtons!!.setProgressDisabledButton(installButton!!.getComponent())
      }
      else {
        nameAndButtons!!.setProgressDisabledButton(gearButton!!)
      }
    }

    if (installButton?.isVisible() == true || gearButton?.isVisible == true) {
      myEnableDisableButton?.isVisible = false
    }
  }

  private suspend fun updateButtonsAndApplyCustomization() {
    updateButtons()
    applyCustomization()
  }

  fun hideProgress() {
    indicator = null
    nameAndButtons?.removeProgressComponent()
    updateReadOnlyProgress()
    applyReadOnlyPreparedUpdate()
  }

  private fun setReadOnlyProgress(progress: PluginProgressState?) {
    readOnlyProgressRequested = progress
    updateReadOnlyProgress()
  }

  private fun updateReadOnlyProgress() {
    val progress = readOnlyProgressRequested?.takeIf { indicator == null }
    val shouldShow = progress != null
    if (shouldShow && readOnlyIndicator == null) {
      readOnlyIndicator = OneLineProgressIndicator(false, false)
      val progressAction = if (isMarketplace && showComponent?.getUpdatePluginDescriptor() == null) {
        checkNotNull(installButton).getComponent()
      }
      else {
        checkNotNull(updateButton)
      }
      progressAction.isVisible = true
      nameAndButtons?.setProgressDisabledButton(progressAction)
      nameAndButtons?.setProgressComponent(null, readOnlyIndicator!!.createBaselineWrapper())
      fullRepaint()
    }
    if (progress != null) {
      when (progress) {
        PluginProgressState.Indeterminate -> readOnlyIndicator?.isIndeterminate = true
        is PluginProgressState.Determinate -> {
          readOnlyIndicator?.isIndeterminate = false
          readOnlyIndicator?.fraction = progress.fraction
        }
      }
    }
    else if (readOnlyIndicator != null) {
      readOnlyIndicator = null
      if (indicator == null) {
        nameAndButtons?.removeProgressComponent()
        applyReadOnlyPreparedUpdate()
      }
      fullRepaint()
    }
  }

  private fun applyReadOnlyPreparedUpdate() {
    val preparedUpdate = readOnlyPreparedUpdate ?: return
    val restartRequired = preparedUpdate.restartRequired
    restartButton?.isVisible = restartRequired && isPluginAvailable
    installButton?.setVisible(false)
    updateButton?.apply {
      isVisible = !restartRequired && isPluginAvailable
      isEnabled = false
      text = IdeBundle.message("plugin.status.installed")
    }
    gearButton?.isVisible = false
    myUninstallButton?.isVisible = false
    myEnableDisableButton?.isVisible = false
    fullRepaint()
  }

  suspend fun finishInstall(
    success: Boolean,
    restartRequired: Boolean,
    installedPlugin: PluginUiModel? = null,
  ) {
    if (pluginManagerCustomizer != null) {
      updateButtonsAndApplyCustomization()
    }
    else {
      if (success) {
        if (restartRequired) {
          updateAfterUninstall(true)
        }
        else {
          val installButton = installButton
          if (installButton != null) {
            installButton.setEnabled(false, IdeBundle.message("plugin.status.installed"))
            if (installButton.isVisible()) {
              installedDescriptorForMarketplace = installedPlugin
              installedDescriptorForMarketplace?.let { descriptorForMarketplace ->
                installButton.setVisible(false)
                ListPluginComponent.setVersionLabelState(myVersion1!!,
                                                         descriptorForMarketplace.version,
                                                         installedPlugin?.isBundledUpdate ?: false)
                myVersion1!!.isVisible = true
                updateEnabledState()
                applyReadOnlyPreparedUpdate()
                return
              }
              updateButton?.isVisible = false
            }
          }
          if (updateButton!!.isVisible) {
            updateButton!!.isEnabled = false
            updateButton!!.text = IdeBundle.message("plugin.status.installed")
          }
          myEnableDisableButton!!.isVisible = false
        }
      }
    }

    applyReadOnlyPreparedUpdate()
    fullRepaint()
  }

  private fun createInstallButton(): PluginInstallButton {
    if (requiresInstallOptionButton(useSecondaryButtons, UiPluginManager.isCombinedPluginManagerEnabled())) {
      val button = InstallOptionButton(useNaturalWidth = layout.useNaturalInstallButtonWidth)
      setDefaultInstallAction(button)
      return button
    }
    val installButton = InstallButton(true)
    installButton.addActionListener { _ ->
      installOrUpdatePlugin()
    }
    return installButton
  }

  private fun setDefaultInstallAction(button: InstallOptionButton) {
    setInstallAction(button) { installOrUpdatePlugin() }
  }

  private fun setInstallAction(button: InstallOptionButton, action: () -> Unit) {
    button.action = object : AbstractAction() {
      override fun actionPerformed(e: ActionEvent?) {
        action()
      }
    }
  }

  private fun installOrUpdatePlugin() {
    val descriptor = plugin ?: return
    val operationUi = operationUi.captureContext(installButton?.getComponent() ?: return)
    if (pluginManagerCustomizer == null) {
      pluginInstallButtonClicked(descriptor.pluginId, PluginManagerSide.FRONTEND, PluginManagerButtonType.DEFAULT)
    }
    PluginModelAsyncOperationsExecutor.performAutoInstall(
      operationLauncher,
      pluginModel,
      descriptor,
      pluginManagerCustomizer,
      operationUi,
    )
  }

  private fun updateEnableForNameAndIcon() {
    val isNotFreeInFreeMode = showComponent?.isNotFreeInFreeMode() == true
    val enabled = pluginModel.isEnabled(descriptorForActions!!) && !isNotFreeInFreeMode
    nameComponent.foreground = if (enabled) null else ListPluginComponent.DisabledColor
    iconLabel?.apply {
      this.isEnabled = enabled
    }
  }

  fun updateEnabledState() {
    if ((isMarketplace && installedDescriptorForMarketplace == null) || plugin == null) {
      return
    }

    if (!pluginModel.isUninstalled(descriptorForActions!!.pluginId)) {
      enableDisableController?.apply {
        this.update()
      }
      val bundled = descriptorForActions!!.isBundled
      gearButton!!.isVisible = !bundled
      myEnableDisableButton!!.isVisible = bundled
    }
    else if (pluginManagerCustomizer != null) {
      enableDisableController?.apply {
        enableDisableController!!.update()
      }
    }

    scheduleNotificationsUpdate()
    updateEnableForNameAndIcon()
    updateErrors()
    updateEnabledForProject()

    updateButton!!.isVisible = isUpdateAvailable()

    fullRepaint()
  }

  private fun isUpdateAvailable(): Boolean {
    val descriptor = descriptorForActions ?: return false
    return updateDescriptor != null && pluginModel.isEnabled(descriptor)
  }

  suspend fun updateAfterUninstall(showRestart: Boolean) {
    if (pluginManagerCustomizer != null) {
      updateButtonsAndApplyCustomization()
      scheduleNotificationsUpdate()
      return
    }
    installButton!!.setVisible(false)
    updateButton!!.isVisible = false
    gearButton!!.isVisible = false
    myUninstallButton?.isVisible = false
    myEnableDisableButton?.apply {
      this.isVisible = false
    }
    restartButton!!.isVisible = isPluginAvailable && showRestart
    val state = UiPluginManager.getInstance().getPluginInstallationState(descriptorForActions!!.pluginId)
    if (!showRestart && state.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART) {
      installButton!!.setVisible(true)
      installButton!!.setEnabled(false, IdeBundle.message("plugins.configurable.uninstalled"))
    }
    updateModeButton?.isVisible = false

    scheduleNotificationsUpdate()
    fullRepaint()
  }

  private fun updateEnabledForProject() {
    val enabledForProject = isEnabledForProject ?: return
    val state = pluginModel.getState(plugin!!)
    enabledForProject.text = state.presentableText
    enabledForProject.icon = AllIcons.General.ProjectConfigurable
  }

  fun startLoading() {
    select(1, true)
    setEmptyState(EmptyState.PROGRESS)
    fullRepaint()
  }

  fun stopLoading() {
    loadingIcon.suspend()
    loadingIcon.isVisible = false
    fullRepaint()
  }

  override fun doLayout() {
    super.doLayout()
    updateIconLocation()
  }

  override fun paint(g: Graphics) {
    super.paint(g)
    updateIconLocation()
  }

  private fun updateIconLocation() {
    if (loadingIcon.isVisible) {
      loadingIcon.updateLocation(this)
    }
  }

  private fun getDescription(): @Nls String? {
    return updateDescriptor?.description?.takeIf { it.isNotBlank() }
           ?: installedPluginMarketplaceNode?.description?.takeIf { it.isNotBlank() }
           ?: plugin?.description?.takeIf { it.isNotBlank() }
  }

  private fun getChangeNotes(): @NlsSafe String? {
    return updateDescriptor?.changeNotes?.takeIf { it.isNotBlank() }
           ?: plugin?.changeNotes?.takeIf { it.isNotBlank() }
           ?: installedPluginMarketplaceNode?.changeNotes?.takeIf { it.isNotBlank() }
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = AccessiblePluginDetailsPageComponent()
    }
    return accessibleContext
  }

  private inner class AccessiblePluginDetailsPageComponent : AccessibleJComponent() {
    override fun getAccessibleName(): String {
      return if (plugin == null) {
        IdeBundle.message("plugins.configurable.plugin.details.page.accessible.name")
      }
      else {
        IdeBundle.message("plugins.configurable.plugin.details.page.accessible.name.0", plugin!!.name)
      }
    }

    override fun getAccessibleRole(): AccessibleRole = AccessibilityUtils.GROUPED_ELEMENTS
  }
}

internal fun requiresInstallOptionButton(useSecondaryButtons: Boolean, combinedPluginManagerEnabled: Boolean): Boolean {
  return useSecondaryButtons || combinedPluginManagerEnabled
}

@ApiStatus.Internal
suspend fun loadPluginDetails(model: PluginUiModel): PluginUiModel? {
  return UiPluginManager.getInstance().loadPluginDetails(model)
}

@ApiStatus.Internal
fun loadAllPluginDetailsSync(existingModel: PluginUiModel, targetModel: PluginUiModel): PluginUiModel? {
  return runBlockingCancellable { loadAllPluginDetails(existingModel, targetModel) }
}

@ApiStatus.Internal
suspend fun loadAllPluginDetails(existingModel: PluginUiModel, targetModel: PluginUiModel): PluginUiModel? {
  if (!existingModel.suggestedFeatures.isEmpty()) {
    targetModel.suggestedFeatures = existingModel.suggestedFeatures
  }

  val externalPluginId = existingModel.externalPluginId ?: return null
  val metadata = UiPluginManager.getInstance().loadPluginMetadata(externalPluginId)
  if (metadata != null) {
    if (metadata.screenshots != null) {
      targetModel.screenShots = metadata.screenshots
      targetModel.externalPluginIdForScreenShots = externalPluginId
    }
    metadata.toPluginUiModel(targetModel)
  }
  loadReviews(targetModel)
  loadDependencyNames(targetModel)
  return targetModel
}

@ApiStatus.Internal
private suspend fun loadReviews(existingModel: PluginUiModel): PluginUiModel {
  val reviews = UiPluginManager.getInstance().loadPluginReviews(existingModel.pluginId, 1) ?: emptyList()
  existingModel.reviewComments = ReviewsPageContainer.firstPage(reviews)
  return existingModel
}

@ApiStatus.Internal
private suspend fun loadDependencyNames(targetModel: PluginUiModel): PluginUiModel {
  val pluginIds = targetModel.dependencies
    .filter { !it.isOptional }
    .map(PluginDependencyModel::pluginId)
    .filter { isNotPlatformAlias(it) }

  targetModel.dependencyNames = UiPluginManager.getInstance().findPluginNames(pluginIds)

  return targetModel
}


internal fun isNotPlatformAlias(pluginId: PluginId): Boolean {
  return if ("com.intellij" == pluginId.idString) false else !looksLikePlatformPluginAlias(pluginId)
}

private fun updateUrlComponent(panel: LinkPanel?, messageKey: String, url: String?) {
  if (panel == null) {
    return
  }

  if (url.isNullOrEmpty()) {
    panel.hide()
  }
  else {
    panel.showWithBrowseUrl(IdeBundle.message(messageKey), false, Supplier { url })
  }
}

private fun getDeletedState(pluginUiModel: PluginUiModel, state: PluginInstallationState): BooleanArray {
  var uninstalled = pluginUiModel.isDeleted

  val uninstalledWithoutRestart = state.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART
  if (!uninstalled) {
    uninstalled = state.status.isRestartRequired()
  }

  return booleanArrayOf(uninstalled, uninstalledWithoutRestart)
}

private fun getPaidPluginLicenseText(isFreemium: Boolean, trialPeriod: Int?): @Nls String {
  val withTrial = trialPeriod != null && trialPeriod != 0
  return when {
    isFreemium -> {
      if (withTrial) {
        IdeBundle.message("label.install.freemium.for.free.with.trial.or", trialPeriod)
      }
      else {
        IdeBundle.message("label.install.freemium.for.free.without.trial.or")
      }
    }
    withTrial -> IdeBundle.message("label.install.paid.with.trial.or", trialPeriod)
    else -> IdeBundle.message("label.install.paid.without.trial")
  }
}

private fun createNotificationPanel(icon: Icon, message: @Nls String): BorderLayoutPanel {
  val panel = createBaseNotificationPanel()

  val notificationLabel = JBLabel()
  notificationLabel.icon = icon
  notificationLabel.verticalTextPosition = SwingConstants.TOP
  notificationLabel.text = HtmlChunk.html().addText(message).toString()

  panel.addToCenter(notificationLabel)
  return panel
}

internal data class PluginDetailsUpdateOperation(
  val plugin: PluginUiModel,
  val updateDescriptor: PluginUiModel,
  val operationUi: PluginOperationUiContext,
)

@RequiresEdt(generateAssertion = false /* IJPL-115548 */)
internal fun capturePluginDetailsUpdateOperation(
  plugin: PluginUiModel?,
  updateDescriptor: PluginUiModel?,
  operationUi: PluginOperationUiHandle,
  modalityComponent: JComponent,
): PluginDetailsUpdateOperation? {
  return PluginDetailsUpdateOperation(
    plugin ?: return null,
    updateDescriptor ?: return null,
    operationUi.captureContext(modalityComponent),
  )
}

private fun createBaseNotificationPanel(): BorderLayoutPanel {
  val panel = BorderLayoutPanel()
  val customLine = JBUI.Borders.customLine(JBUI.CurrentTheme.Banner.INFO_BACKGROUND, 1, 0, 1, 0)
  panel.border = JBUI.Borders.merge(JBUI.Borders.empty(10), customLine, true)
  panel.background = JBUI.CurrentTheme.Banner.INFO_BACKGROUND
  return panel
}

internal data class PluginDetailsPageLayout(
  val contentHorizontalInset: Int,
  val tabStripLeftInset: Int,
  val overviewRightInset: Int,
  val overviewImagesRightInset: Int,
  val tabContentHorizontalInset: Int?,
  val actionRowOutset: Int,
  val useNaturalInstallButtonWidth: Boolean,
  val singleRowTabs: Boolean,
) {
  companion object {
    val Legacy = PluginDetailsPageLayout(
      contentHorizontalInset = 20,
      tabStripLeftInset = 0,
      overviewRightInset = 0,
      overviewImagesRightInset = 16,
      tabContentHorizontalInset = null,
      actionRowOutset = 0,
      useNaturalInstallButtonWidth = false,
      singleRowTabs = false,
    )
    val Unified = PluginDetailsPageLayout(
      contentHorizontalInset = 16,
      tabStripLeftInset = 12,
      overviewRightInset = 16,
      overviewImagesRightInset = 0,
      tabContentHorizontalInset = 16,
      actionRowOutset = 3,
      useNaturalInstallButtonWidth = true,
      singleRowTabs = true,
    )
  }
}

private fun createInsetRowsPanel(inset: Int): NonOpaquePanel {
  return object : NonOpaquePanel(vertical(8, horGrow = ListLayout.GrowPolicy.NO_GROW)) {
    // An empty group must not add a gap below the action row.
    override fun isVisible(): Boolean = super.isVisible() && components.any { it.isVisible }
  }.apply {
    border = JBUI.Borders.emptyLeft(inset)
  }
}

private fun createMainBorder(horizontalInset: Int, actionRowOutset: Int): CustomLineBorder {
  return object : CustomLineBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, JBUI.insetsTop(1)) {
    @Suppress("UseDPIAwareInsets") // values are already scaled
    override fun getBorderInsets(c: Component): Insets {
      val inset = JBUI.scale(horizontalInset)
      return Insets(JBUI.scale(15), inset - JBUI.scale(actionRowOutset), 0, inset)
    }
  }
}

private fun createNameComponent(): JEditorPane {
  val editorPane: JEditorPane = object : JEditorPane() {
    var baselineComponent: JLabel? = null

    override fun getBaseline(width: Int, height: Int): Int {
      var baselineComponent = baselineComponent
      if (baselineComponent == null) {
        baselineComponent = JLabel()
        this.baselineComponent = baselineComponent
        baselineComponent.font = font
      }
      baselineComponent.text = text
      val size = baselineComponent.preferredSize
      return baselineComponent.getBaseline(size.width, size.height)
    }

    override fun getPreferredSize(): Dimension {
      val size = super.getPreferredSize()
      if (size.height == 0) {
        size.height = minimumSize.height
      }
      return size
    }

    override fun updateUI() {
      super.updateUI()
      font = labelFont.deriveFont(Font.BOLD, 18f)
    }
  }

  UIUtil.convertToLabel(editorPane)
  editorPane.caret = EmptyCaret.INSTANCE

  editorPane.font = JBFont.create(labelFont.deriveFont(Font.BOLD, 18f))

  @Suppress("HardCodedStringLiteral")
  val text: @NlsSafe String = HtmlChunk.html().children(HtmlChunk.span().children(HtmlChunk.text("Foo"))).toString()
  editorPane.text = text
  editorPane.minimumSize = editorPane.preferredSize
  editorPane.text = null

  return editorPane
}

private fun setTabContainerBorder(pane: JComponent) {
  val tabContainer = UIUtil.uiChildren(pane).find { it.javaClass.simpleName == "TabContainer" }
  if (tabContainer is JComponent) {
    tabContainer.border = SideBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, SideBorder.BOTTOM)
  }
}

private interface PluginDetailsTabs {
  val component: JComponent

  var selectedIndex: Int

  fun addTab(title: @Nls String, component: JComponent)

  fun setEnabledAt(index: Int, enabled: Boolean)
}

private class SwingPluginDetailsTabs(private val pane: JBTabbedPane) : PluginDetailsTabs {
  override val component: JComponent
    get() = pane

  override var selectedIndex: Int
    get() = pane.selectedIndex
    set(value) {
      pane.selectedIndex = value
    }

  override fun addTab(title: @Nls String, component: JComponent) {
    val insets = pane.tabComponentInsets
    pane.tabComponentInsets = JBInsets.emptyInsets()
    try {
      pane.addTab(title, component)
    }
    finally {
      pane.tabComponentInsets = insets
    }
  }

  override fun setEnabledAt(index: Int, enabled: Boolean) {
    pane.setEnabledAt(index, enabled)
    pane.getTabComponentAt(index)?.isEnabled = enabled
  }
}

private class IntelliJPluginDetailsTabs(
  private val tabs: JBTabs,
  override val component: JComponent,
) : PluginDetailsTabs {
  override var selectedIndex: Int
    get() = tabs.selectedInfo?.let(tabs::getIndexOf) ?: -1
    set(value) {
      tabs.select(tabs.getTabAt(value), false)
    }

  override fun addTab(title: @Nls String, component: JComponent) {
    tabs.addTab(TabInfo(component).setText(title))
  }

  override fun setEnabledAt(index: Int, enabled: Boolean) {
    tabs.getTabAt(index).isEnabled = enabled
  }
}

private fun createRequiredPluginsComponent(): JEditorPane {
  val editorPane = JEditorPane()
  UIUtil.convertToLabel(editorPane)
  editorPane.caret = EmptyCaret.INSTANCE
  editorPane.foreground = ListPluginComponent.GRAY_COLOR
  editorPane.contentType = "text/plain"
  return editorPane
}
