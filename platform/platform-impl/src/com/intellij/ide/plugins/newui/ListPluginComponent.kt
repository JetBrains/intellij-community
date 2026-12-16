// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.ListPluginModel
import com.intellij.ide.plugins.PluginEnableDisableAction
import com.intellij.ide.plugins.PluginEnabledState
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.PluginsGroupType
import com.intellij.ide.plugins.getUiInspectorContextFor
import com.intellij.ide.plugins.marketplace.statistics.PluginManagerUsageCollector
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerButtonType
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerSide
import com.intellij.internal.inspector.PropertyBean
import com.intellij.internal.inspector.UiInspectorContextProvider
import com.intellij.internal.inspector.UiInspectorUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.util.AbstractProgressIndicatorExBase
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ex.ProgressIndicatorEx
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ColorUtil
import com.intellij.ui.Gray
import com.intellij.ui.JBColor
import com.intellij.ui.LicensingFacade
import com.intellij.ui.RelativeFont
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.OnOffButton
import com.intellij.ui.components.labels.LinkListener
import com.intellij.ui.components.panels.NonOpaquePanel
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.IconUtil
import com.intellij.util.PlatformUtils
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.system.OS
import com.intellij.util.ui.AbstractLayoutManager
import com.intellij.util.ui.AsyncProcessIcon
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JBValue
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.AccessibleContextUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.ActionListener
import java.awt.event.KeyEvent
import java.lang.Deprecated
import java.util.Arrays
import java.util.Collections
import java.util.StringJoiner
import java.util.function.BooleanSupplier
import java.util.function.Function
import java.util.function.Supplier
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.SwingConstants
import javax.swing.UIManager
import javax.swing.plaf.ButtonUI
import javax.swing.text.BadLocationException
import javax.swing.text.JTextComponent

/** Constructor-time row semantics which do not have a complete in-place update operation. */
internal data class PluginRowRenderKey(
  val pluginId: PluginId,
  val groupType: PluginsGroupType,
  val marketplace: Boolean,
  val name: @NlsSafe String?,
  val tags: List<@Nls String>,
  val downloads: @NlsSafe String?,
  val rating: @NlsSafe String?,
  val installedCounterpartPresent: Boolean,
  val version: @NlsSafe String?,
  val versionIsBundledUpdate: Boolean,
  val vendor: @NlsSafe String?,
  val licenseProductCode: String?,
  val licenseOptional: Boolean,
  val bundled: Boolean,
  val requiresUpgrade: Boolean,
  val compatible: Boolean,
  val available: Boolean,
  val disableAllowed: Boolean,
  val restrictedByProduct: Boolean,
  val listCustomizerClassName: String,
  val pluginManagerCustomizerClassName: String?,
  val preparedUpdate: PluginPreparedUpdateState?,
)

internal enum class UnifiedPluginRowMetrics(val iconGap: Int, val textGap: Int, val coreHeight: Int, val verticalInset: Int) {
  Standard(8, 8, 40, 12),
  Compact(12, 4, 36, 8);

  fun contentBorder(outerHorizontalInset: Int = HORIZONTAL_OUTER_INSET) = JBUI.Borders.empty(verticalInset, 8 + outerHorizontalInset)

  companion object {
    const val HORIZONTAL_OUTER_INSET = 8

    fun forCompactRows(compact: Boolean): UnifiedPluginRowMetrics = if (compact) Compact else Standard
  }
}

@ApiStatus.Internal
class ListPluginComponent private constructor(
  pluginModelFacade: PluginModelFacade,
  pluginUiModel: PluginUiModel,
  group: PluginsGroup,
  listModel: ListPluginModel,
  searchListener: LinkListener<Any>,
  coroutineScope: CoroutineScope,
  private val myOperationLauncher: PluginOperationLauncher,
  operationUiBridge: PluginOperationUiBridge?,
  marketplace: Boolean,
  precomputedRenderKey: PluginRowRenderKey?,
  registerInstallingWithoutGroup: Boolean,
  private val myUseSecondaryButtons: Boolean,
  private val myUseBadgeTags: Boolean,
  private val myUseIslandSelection: Boolean,
  private val myUseToggleForEnablement: Boolean,
  private val myPluginIconScale: Float,
  private val myUseUnifiedRowLayout: Boolean,
  private val myUseCompactUnifiedRowLayout: Boolean,
  leadingAction: JComponent?,
  @Suppress("UNUSED_PARAMETER") constructorMarker: Unit,
) : SelectablePanel() {
  internal constructor(
    pluginModelFacade: PluginModelFacade,
    pluginUiModel: PluginUiModel,
    group: PluginsGroup,
    listModel: ListPluginModel,
    searchListener: LinkListener<Any>,
    coroutineScope: CoroutineScope,
    operationLauncher: PluginOperationLauncher,
    operationUiBridge: PluginOperationUiBridge?,
    marketplace: Boolean,
    secondaryButtons: Boolean = false,
    badgeTags: Boolean = false,
    islandSelection: Boolean = false,
    toggleForEnablement: Boolean = false,
    pluginIconScale: Float = 1.0f,
    unifiedRowLayout: Boolean = false,
    compactUnifiedRowLayout: Boolean = false,
  ) : this(
    pluginModelFacade,
    pluginUiModel,
    group,
    listModel,
    searchListener,
    coroutineScope,
    operationLauncher,
    operationUiBridge,
    marketplace,
    null,
    false,
    secondaryButtons,
    badgeTags,
    islandSelection,
    toggleForEnablement,
    pluginIconScale,
    unifiedRowLayout,
    compactUnifiedRowLayout,
    null,
    Unit,
  )

  internal constructor(
    pluginModelFacade: PluginModelFacade,
    pluginUiModel: PluginUiModel,
    group: PluginsGroup,
    listModel: ListPluginModel,
    searchListener: LinkListener<Any>,
    coroutineScope: CoroutineScope,
    operationLauncher: PluginOperationLauncher,
    operationUiBridge: PluginOperationUiBridge?,
    marketplace: Boolean,
    renderKey: PluginRowRenderKey,
    registerInstallingWithoutGroup: Boolean = false,
    secondaryButtons: Boolean = false,
    badgeTags: Boolean = false,
    islandSelection: Boolean = false,
    toggleForEnablement: Boolean = false,
    pluginIconScale: Float = 1.0f,
    unifiedRowLayout: Boolean = false,
    compactUnifiedRowLayout: Boolean = false,
    leadingAction: JComponent? = null,
  ) : this(
    pluginModelFacade,
    pluginUiModel,
    group,
    listModel,
    searchListener,
    coroutineScope,
    operationLauncher,
    operationUiBridge,
    marketplace,
    renderKey,
    registerInstallingWithoutGroup,
    secondaryButtons,
    badgeTags,
    islandSelection,
    toggleForEnablement,
    pluginIconScale,
    unifiedRowLayout,
    compactUnifiedRowLayout,
    leadingAction,
    Unit,
  )

  constructor(
    pluginModelFacade: PluginModelFacade,
    pluginUiModel: PluginUiModel,
    group: PluginsGroup,
    listModel: ListPluginModel,
    searchListener: LinkListener<Any>,
    coroutineScope: CoroutineScope,
    marketplace: Boolean,
  ) : this(
    pluginModelFacade,
    pluginUiModel,
    group,
    listModel,
    searchListener,
    coroutineScope,
    PluginOperationLauncher(coroutineScope),
    null,
    marketplace,
  )

  private val myModelFacade: PluginModelFacade = pluginModelFacade
  private val mySearchListener: LinkListener<Any> = searchListener
  private val myMarketplace: Boolean = marketplace
  private val myGroup: PluginsGroup = group
  private val myRenderKey = precomputedRenderKey ?: createRenderKey(pluginModelFacade, pluginUiModel, group, listModel, marketplace)
  private val myIsAvailable: Boolean = myRenderKey.available

  /** FIXME value logic is duplicated with {@link com.intellij.ide.plugins.newui.PluginDetailsPageComponent} */
  private val myIsDisableAllowed: Boolean = myRenderKey.disableAllowed
  private val myIsNotFreeInFreeMode: Boolean = myRenderKey.restrictedByProduct
  private var myPlugin: PluginUiModel = pluginUiModel
  private var myInstalledPluginMarketplaceNode: PluginUiModel? = null
  private var myOnlyUpdateMode = false
  private var myAfterUpdate = false

  @JvmField
  var myUpdateDescriptor: PluginUiModel? = null

  @JvmField
  var myInstalledDescriptorForMarketplace: PluginUiModel? = null

  private val myNameComponent = JBLabel()
  private val myIconComponent = JLabel(scalePluginIcon(AllIcons.Plugins.PluginLogo))
  private val unifiedMetrics = UnifiedPluginRowMetrics.forCompactRows(myUseCompactUnifiedRowLayout)
  private val myLayout = BaselineLayout()
  private var successfullyFinishedOnce = false

  @JvmField
  var myRestartButton: JButton? = null

  @JvmField
  var myInstallButton: InstallButton? = null
  private var myInstallButtonType = PluginManagerButtonType.DEFAULT

  @JvmField
  var myUpdateButton: JButton? = null
  private var myEnableDisableButton: JToggleButton? = null
  private var myHasErrors = false
  private var myExpectedExplanations: List<@Nls String> = emptyList()
  private var myChooseUpdateButton: JCheckBox? = null
  private var myAlignButton: JComponent? = null
  private var myMetricsPanel: JPanel? = null
  private var myRating: JLabel? = null
  private var myDownloads: JLabel? = null
  private var myVersion: JLabel? = null
  private var myVendor: JLabel? = null
  private var myLicensePanel: LicensePanel? = null
  private var myUpdateLicensePanel: LicensePanel? = null
  private var myErrorPanel: JPanel? = null
  private var myErrorComponent: ErrorComponent? = null
  private var myUnknownUpdateSourceWarningPane: JTextComponent? = null
  private var myIsUpdateSourceUnknown = false
  private var myIndicator: ProgressIndicatorEx? = null
  private var myIndicatorReadOnly = false
  private var myEventHandler: EventHandler? = null
  private var myCustomizer: PluginManagerCustomizer? = null
  private val myUiCoroutineScope: CoroutineScope = coroutineScope.childScope("Plugin row ${pluginUiModel.pluginId}")
  private val myOperationUi = operationUiBridge?.createHandle(this) ?: PluginOperationUiHandle(this)
  private var mySelection: EventHandler.SelectionType = EventHandler.SelectionType.NONE
  private var myClosed = false

  init {
    myInstalledDescriptorForMarketplace = listModel.installedModels.get(pluginUiModel.pluginId)
    val pluginId = myPlugin.pluginId
    val pluginInstallationState = listModel.pluginInstallationStates.get(pluginId)
    pluginModelFacade.addComponent(this, registerInstallingWithoutGroup)
    myCustomizer = if (UiPluginManager.isCombinedPluginManagerEnabled()) PluginManagerCustomizer.getInstance() else null
    isOpaque = true
    border = if (myUseIslandSelection) {
      unifiedMetrics.contentBorder()
    }
    else {
      JBUI.Borders.empty(10)
    }
    if (myUseIslandSelection) {
      selectionArc = JBUI.scale(8)
      selectionInsets = JBUI.insets(0, UnifiedPluginRowMetrics.HORIZONTAL_OUTER_INSET)
    }
    layout = myLayout

    myIconComponent.verticalAlignment = SwingConstants.TOP
    myIconComponent.isOpaque = false
    myLayout.setIconComponent(myIconComponent)

    myNameComponent.setText(myRenderKey.name)
    myLayout.setNameComponent(myNameComponent)

    createTag()
    leadingAction?.let(myLayout::addButtonComponent)

    if (myIsAvailable) {
      createButtons(listModel.installedModels.get(pluginId), pluginInstallationState)
      createMetricsPanel()
      createLicensePanel()
    }
    else {
      createNotAvailableMarker(myRenderKey.compatible)
    }

    if (marketplace && myInstalledDescriptorForMarketplace == null) {
      updateIcon(false, !myIsAvailable)
    }
    else {
      updateErrors(listModel.errors.getOrDefault(pluginId, Collections.emptyList()))
      updateExpectedExplanations(listModel.expectedExplanations[pluginId].orEmpty())
    }

    createUnknownUpdateSourceWarningPanel(listModel.updateSources[pluginId], pluginInstallationState)

    if (myModelFacade.isPluginInstallingOrUpdating(pluginUiModel)) {
      showProgress(false)
    }
    updateColors(EventHandler.SelectionType.NONE)

    putClientProperty(AccessibleContext.ACCESSIBLE_NAME_PROPERTY, myRenderKey.name)

    UiInspectorUtil.registerProvider(this, PluginIdUiInspectorContextProvider())

    try {
      getListPluginComponentCustomizer().processListPluginComponent(this)
    }
    catch (e: Exception) {
      LOG.error("Error while customizing list plugin component", e)
    }
  }

  fun getGroup(): PluginsGroup {
    return myGroup
  }

  fun getSelection(): EventHandler.SelectionType {
    return mySelection
  }

  fun setSelection(type: EventHandler.SelectionType) {
    setSelection(type, type == EventHandler.SelectionType.SELECTION)
  }

  fun setSelection(type: EventHandler.SelectionType, scrollAndFocus: Boolean) {
    mySelection = type

    if (scrollAndFocus) {
      val parent = parent as JComponent?
      if (parent != null) {
        scrollToVisible(parent, bounds)

        if (type == EventHandler.SelectionType.SELECTION && HANDLE_FOCUS_ON_SELECTION.get()) {
          IdeFocusManager.getGlobalInstance().doWhenFocusSettlesDown { IdeFocusManager.getGlobalInstance().requestFocus(this, true) }
        }
      }
    }

    updateColors(type)
    repaint()
  }

  fun onSelection(runnable: Runnable) {
    try {
      HANDLE_FOCUS_ON_SELECTION.set(false)
      runnable.run()
    }
    finally {
      HANDLE_FOCUS_ON_SELECTION.set(true)
    }
  }

  private fun createNotAvailableMarker(compatible: Boolean) {
    myInstallButton = createInstallButton()
    if (!compatible) {
      setupNotCompatibleMarkerButton()
    }
    else {
      setupNotAllowedMarkerButton()
    }
    myLayout.addButtonComponent(myInstallButton!!)
  }

  private fun setupNotCompatibleMarkerButton() {
    val myInstallButton = myInstallButton!!
    myInstallButton.setButtonColors(false)
    myInstallButton.setEnabled(false, IdeBundle.message("plugins.configurable.unavailable.for.platform"))
    myInstallButton.toolTipText = IdeBundle.message("plugins.configurable.plugin.unavailable.for.platform", OS.CURRENT)
  }

  private fun setupNotAllowedMarkerButton() {
    val myInstallButton = myInstallButton!!
    if (myMarketplace || myModelFacade.getState(myPlugin).isDisabled) {
      myInstallButton.setButtonColors(false)
      myInstallButton.setEnabled(false, IdeBundle.message("plugin.status.not.allowed"))
      myInstallButton.toolTipText = IdeBundle.message("plugin.status.not.allowed.tooltip")
    }
    else {
      myInstallButton.setButtonColors(false)
      myInstallButton.setEnabled(true, IdeBundle.message("plugin.status.not.allowed.but.enabled"))
      myInstallButton.text = IdeBundle.message("plugin.status.not.allowed.but.enabled")
      myInstallButton.toolTipText = IdeBundle.message("plugin.status.not.allowed.tooltip.but.enabled")
      myInstallButton.setBorderColor(JBColor.red)
      myInstallButton.setTextColor(JBColor.red)
      myInstallButton.addActionListener {
        myModelFacade.disable(myPlugin)
        setupNotAllowedMarkerButton()
      }
    }
    ColorButton.setWidth72(myInstallButton)
  }

  private fun createButtons(installedModel: PluginUiModel?, installationState: PluginInstallationState?) {
    var installationState = installationState
    if (installationState == null) {
      installationState = PluginInstallationState(false, null)
    }
    if (myMarketplace) {
      if (installationState.status == PluginStatus.INSTALLED_AND_REQUIRED_RESTART) {
        myRestartButton = RestartButton(myModelFacade, myUseSecondaryButtons)
        myLayout.addButtonComponent(myRestartButton!!)
      }
      else {
        val showInstall = installedModel == null

        myInstallButton = createInstallButton()
        myLayout.addButtonComponent(myInstallButton!!)

        myInstallButton!!.addActionListener {
          installPlugin(myInstallButtonType)
        }
        myInstallButton!!.setEnabled(showInstall, IdeBundle.message("plugin.status.installed"))

        ColorButton.setWidth72(myInstallButton!!)

        myInstalledDescriptorForMarketplace = installedModel
        myInstallButton!!.isVisible = showInstall

        if (myInstalledDescriptorForMarketplace != null && myInstalledDescriptorForMarketplace!!.isDeleted) {
          if (installationState.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART) {
            myInstallButton!!.isVisible = true
            myInstallButton!!.setEnabled(false, IdeBundle.message("plugins.configurable.uninstalled"))
            myInstallButton!!.preferredSize = null
            myAfterUpdate = true
          }
          else {
            myRestartButton = RestartButton(myModelFacade, myUseSecondaryButtons)
            myLayout.addButtonComponent(myRestartButton!!)

            myModelFacade.addUninstalled(myInstalledDescriptorForMarketplace!!.pluginId)
          }
        }
        else {
          createEnableDisableButton(Supplier { getInstalledDescriptorForMarketplace()!! })
          myEnableDisableButton!!.isVisible = !showInstall

          if (!showInstall) {
            updateEnabledStateUI()
          }
        }
      }
    }
    else {
      if (myPlugin.isDeleted) {
        if (installationState.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART) {
          addInstalledStatusButton("plugins.configurable.uninstalled")
          myAfterUpdate = true
        }
        else {
          myRestartButton = RestartButton(myModelFacade, myUseSecondaryButtons)
          myLayout.addButtonComponent(myRestartButton!!)

          myModelFacade.addUninstalled(myPlugin.pluginId)
        }
      }
      else {
        if (installationState.status == PluginStatus.INSTALLED_AND_REQUIRED_RESTART ||
            installationState.status == PluginStatus.UPDATED_WITH_RESTART) {
          myRestartButton = RestartButton(myModelFacade, myUseSecondaryButtons)
          myLayout.addButtonComponent(myRestartButton!!)
        }
        else if (installedModel == null && installationState.status == PluginStatus.INSTALLED_WITHOUT_RESTART) {
          addInstalledStatusButton("plugins.configurable.installed")
        }
        else {
          createEnableDisableButton(Supplier { getPluginModel() })
          updateEnabledStateUI()
        }
      }

      myAlignButton = object : JComponent() {
        override fun getPreferredSize(): Dimension {
          return if (myEnableDisableButton != null) {
            myEnableDisableButton!!.preferredSize
          }
          else {
            super.getPreferredSize()
          }
        }

        override fun isFocusable(): Boolean {
          return false
        }
      }
      myLayout.addButtonComponent(myAlignButton!!)
      myAlignButton!!.isOpaque = false
    }

    try {
      getListPluginComponentCustomizer().processCreateButtons(this)
    }
    catch (e: Exception) {
      LOG.error("Error while customizing create buttons", e)
    }
  }

  private fun installPlugin(buttonType: PluginManagerButtonType) {
    val operationUi = myOperationUi.captureContext(myInstallButton!!)
    if (myCustomizer == null) {
      PluginManagerUsageCollector.pluginInstallButtonClicked(myPlugin.pluginId, PluginManagerSide.FRONTEND, buttonType)
    }
    PluginModelAsyncOperationsExecutor.performAutoInstall(
      myOperationLauncher, myModelFacade, myPlugin, myCustomizer, operationUi,
    )
  }

  private fun clickInstallButton(buttonType: PluginManagerButtonType) {
    val previousButtonType = myInstallButtonType
    myInstallButtonType = buttonType
    try {
      myInstallButton!!.doClick()
    }
    finally {
      myInstallButtonType = previousButtonType
    }
  }

  private fun createInstallButton(): InstallButton {
    return InstallButton(false, myRenderKey.requiresUpgrade, myUseSecondaryButtons)
  }

  private fun createEnableDisableButton(modelFunction: Supplier<PluginUiModel>) {
    myEnableDisableButton = createEnableDisableButton(ActionListener {
      val pluginToSwitch = modelFunction.get()
      val action = if (myModelFacade.getState(myPlugin).isDisabled) {
        PluginEnableDisableAction.ENABLE_GLOBALLY
      }
      else {
        PluginEnableDisableAction.DISABLE_GLOBALLY
      }
      myModelFacade.setEnabledState(Collections.singletonList(pluginToSwitch), action)
    }, myUseToggleForEnablement)

    myLayout.addButtonComponent(myEnableDisableButton!!)
    myEventHandler?.add(myEnableDisableButton!!)
    myEnableDisableButton!!.isOpaque = false
    myEnableDisableButton!!.isEnabled = myIsDisableAllowed
    myEnableDisableButton!!.accessibleContext.setAccessibleName(IdeBundle.message("plugins.configurable.enable.checkbox.accessible.name"))
  }

  private fun createMetricsPanel() {
    myMetricsPanel = NonOpaquePanel(TextHorizontalLayout(JBUIScale.scale(7)))
    myMetricsPanel!!.border = JBUI.Borders.emptyTop(if (myUseUnifiedRowLayout) 0 else 5)
    myLayout.addLineComponent(myMetricsPanel!!)
    if (myMarketplace) {
      val downloads = myRenderKey.downloads
      if (downloads != null) {
        myDownloads = createMetadataLabel(myMetricsPanel!!, null, downloads, AllIcons.Plugins.Downloads)
      }

      val rating = myRenderKey.rating
      if (rating != null) {
        myRating = createMetadataLabel(myMetricsPanel!!, null, rating, AllIcons.Plugins.Rating)
      }
      val version = myRenderKey.version
      val displayVersion: @NlsSafe String = version ?: ""
      myVersion = createMetadataVersionLabel(myMetricsPanel!!, displayVersion, myRenderKey.versionIsBundledUpdate)
      myVersion!!.isVisible = version != null
    }
    else {
      val version = myRenderKey.version
      if (version != null) {
        myVersion = createMetadataVersionLabel(myMetricsPanel!!, version, myRenderKey.versionIsBundledUpdate)
      }
    }

    val vendor = myRenderKey.vendor
    if (vendor != null) {
      myVendor = createMetadataLabel(myMetricsPanel!!, TextHorizontalLayout.FIX_LABEL, vendor, null)
    }

  }

  private fun createMetadataLabel(panel: JPanel, constraints: Any?, text: @Nls String?, icon: Icon?): JLabel {
    val label = createRatingLabel(panel, constraints, text, icon, null, false)
    return if (myUseUnifiedRowLayout) RelativeFont.SMALL.install(label) else PluginManagerConfigurable.setTinyFont(label)
  }

  private fun createMetadataVersionLabel(panel: JPanel, text: @Nls String?, isBundledUpdate: Boolean): JLabel {
    return createMetadataLabel(panel, null, null, null).also {
      setVersionLabelState(it, text, isBundledUpdate)
    }
  }

  private fun createTag() {
    val tag: @NlsSafe String = if (myUseBadgeTags) {
      myRenderKey.tags.firstOrNull(PluginTagBadge::isColored) ?: return
    }
    else {
      myRenderKey.tags.firstOrNull() ?: return
    }
    val tagComponent = if (myUseBadgeTags) PluginTagBadge.create(tag, mySearchListener) else createTagComponent(tag)
    if (myIsNotFreeInFreeMode) {
      tagComponent.toolTipText = UnavailableWithoutSubscriptionComponent.getHelpTooltip()
    }
    myLayout.setTagComponent(if (myUseBadgeTags) tagComponent else PluginManagerConfigurable.setTinyFont(tagComponent))
  }

  private fun createTagComponent(tag: @Nls String): TagComponent {
    val component = TagComponent(tag)
    //noinspection unchecked
    component.setListener(mySearchListener, component)
    return component
  }

  private fun setTagTooltip(text: @Nls String?) {
    if (myLayout.myTagComponent != null) {
      myLayout.myTagComponent!!.toolTipText = text
    }
  }

  private fun createLicensePanel() {
    val productCode = myRenderKey.licenseProductCode
    val instance = LicensingFacade.getInstance()
    if (productCode == null || instance == null || LicensePanel.isEA2Product(productCode)) {
      return
    }

    val licensePanel = LicensePanel(true)

    val stamp = instance.getConfirmationStamp(productCode)
    if (stamp == null) {
      if (ApplicationManager.getApplication().isEAP &&
          Arrays.asList("release", "true").contains(System.getProperty("eap.require.license"))) {
        setTagTooltip(IdeBundle.message("label.text.plugin.eap.license.not.required"))
        return
      }

      if (myRenderKey.licenseOptional) {
        return // do not show "No License" for Freemium plugins
      }

      licensePanel.setText(IdeBundle.message("label.text.plugin.no.license"), true, false)
    }
    else {
      licensePanel.setTextFromStamp(stamp, instance.getExpirationDate(productCode))
    }
    setTagTooltip(licensePanel.getMessage())

    if (licensePanel.isNotification()) {
      licensePanel.border = JBUI.Borders.emptyTop(if (myUseUnifiedRowLayout) 0 else 3)
      //licensePanel.setLink("Manage licenses", () -> { XXX }, false);
      myLayout.addLineComponent(licensePanel)
      myLicensePanel = licensePanel
    }
  }

  fun setOnlyUpdateMode(installedPlugin: PluginUiModel?) {
    myOnlyUpdateMode = true

    removeButtons(false)

    myChooseUpdateButton = JCheckBox(null as String?, true)
    myLayout.setCheckBoxComponent(myChooseUpdateButton!!)
    myChooseUpdateButton!!.isOpaque = false
    myChooseUpdateButton!!.accessibleContext.setAccessibleName(IdeBundle.message("plugins.configurable.choose.update.checkbox.accessible.name"))

    if (installedPlugin != null) {
      if (myDownloads != null) {
        myMetricsPanel!!.remove(myDownloads)
      }
      if (myRating != null) {
        myMetricsPanel!!.remove(myRating)
      }
      if (myVendor != null) {
        myMetricsPanel!!.remove(myVendor)
      }
      if (myVersion != null) {
        myMetricsPanel!!.remove(myVersion)
      }

      val version = NewUiUtil.getUpdateVersionText(installedPlugin.version, myPlugin.version)
      val size = myPlugin.presentableSize()
      myVersion = createRatingLabel(
        myMetricsPanel!!,
        null,
        if (size != null) "$version | $size" else version,
        null,
        null,
        false,
      )
    }

    updateColors(EventHandler.SelectionType.NONE)
  }

  fun getChooseUpdateButton(): JCheckBox? {
    return myChooseUpdateButton
  }

  fun setUpdateDescriptor(updateDescriptor: PluginUiModel?) {
    if (myMarketplace && myInstalledDescriptorForMarketplace == null ||
        updateDescriptor != null && myModelFacade.isUninstalled(updateDescriptor.pluginId)) {
      return
    }
    if (myUpdateDescriptor == null && updateDescriptor == null) {
      return
    }
    if (myIndicator != null || isRestartEnabled()) {
      return
    }

    myUpdateDescriptor = updateDescriptor

    val descriptorForActions = getDescriptorForActions()

    if (updateDescriptor == null) {
      if (myVersion != null) {
        setVersionLabelState(myVersion!!, descriptorForActions.version, descriptorForActions.isBundledUpdate)
      }
      if (myUpdateLicensePanel != null) {
        myLayout.removeLineComponent(myUpdateLicensePanel!!)
        myUpdateLicensePanel = null
      }
      if (myUpdateButton != null) {
        myUpdateButton!!.isVisible = false
      }
      if (myAlignButton != null) {
        myAlignButton!!.isVisible = false
      }
    }
    else {
      if (myVersion != null) {
        setVersionLabelState(myVersion!!, descriptorForActions.version, descriptorForActions.isBundledUpdate)
      }
      if (descriptorForActions.productCode == null && updateDescriptor.productCode != null &&
          !descriptorForActions.isBundled && !LicensePanel.isEA2Product(updateDescriptor.productCode) &&
          !LicensePanel.shouldSkipPluginLicenseDescriptionPublishing(updateDescriptor)) {
        if (myUpdateLicensePanel == null) {
          myUpdateLicensePanel = LicensePanel(true)
          myLayout.addLineComponent(myUpdateLicensePanel!!)
          myUpdateLicensePanel!!.border = JBUI.Borders.emptyTop(if (myUseUnifiedRowLayout) 0 else 3)
          myUpdateLicensePanel!!.isVisible = myErrorPanel == null
          if (myEventHandler != null) {
            myEventHandler!!.addAll(myUpdateLicensePanel!!)
          }
        }

        myUpdateLicensePanel!!.showBuyPluginWithText(
          IdeBundle.message("label.next.plugin.version.is"),
          true,
          false,
          { updateDescriptor },
          true,
          true,
        )
      }
      if (myUpdateButton == null) {
        myUpdateButton = UpdateButton(myUseSecondaryButtons)
        myLayout.addButtonComponent(myUpdateButton!!, 0)
        myUpdateButton!!.addActionListener {
          getUpdateActionDescriptors()?.let { (descriptorForActions, currentUpdateDescriptor) ->
            updatePlugin(descriptorForActions, currentUpdateDescriptor)
          }
        }
      }
      else if (!successfullyFinishedOnce) {
        myUpdateButton!!.isEnabled = true
        myUpdateButton!!.isVisible = true
      }
      if (myAlignButton != null) {
        myAlignButton!!.isVisible = myEnableDisableButton != null && !myEnableDisableButton!!.isVisible
      }
    }

    fullRepaint()
  }

  internal fun removeOuterHorizontalInsets() {
    border = unifiedMetrics.contentBorder(outerHorizontalInset = 0)
    selectionInsets = JBUI.emptyInsets()
  }

  fun setListeners(eventHandler: EventHandler) {
    myEventHandler = eventHandler
    eventHandler.addAll(this)
  }

  fun updateColors(type: EventHandler.SelectionType) {
    val background = PluginManagerConfigurable.MAIN_BG_COLOR
    val foreground = if (type == EventHandler.SelectionType.NONE) {
      background
    }
    else if (type == EventHandler.SelectionType.HOVER) {
      HOVER_COLOR
    }
    else {
      SELECTION_COLOR
    }

    val rowColor = JBColor.lazy { ColorUtil.alphaBlending(foreground, background) }
    if (myUseIslandSelection) {
      setBackground(background)
      selectionColor = rowColor.takeIf { type != EventHandler.SelectionType.NONE }
      updateForegroundColors(GRAY_COLOR)
    }
    else {
      selectionColor = null
      updateColors(rowColor)
    }
  }

  private fun updateColors(background: Color) {
    setBackground(background)
    updateForegroundColors(GRAY_COLOR)
  }

  private fun updateForegroundColors(grayedFg: Color) {
    var nameForeground: Color? = null
    var otherForeground: Color = grayedFg
    var calcColor = true

    if (mySelection != EventHandler.SelectionType.NONE) {
      val color = UIManager.getColor("Plugins.selectionForeground")
      if (color != null) {
        nameForeground = color
        otherForeground = color
        calcColor = false
      }
    }

    if (calcColor && !myIsAvailable) {
      calcColor = false
      nameForeground = DisabledColor
      otherForeground = DisabledColor
    }

    if (calcColor && (!myMarketplace || myInstalledDescriptorForMarketplace != null)) {
      val plugin = getDescriptorForActions()
      val disabled =
        myModelFacade.isUninstalled(plugin.pluginId) || myExpectedExplanations.isNotEmpty() ||
        !myModelFacade.isPluginInstallingOrUpdating(myPlugin) && !isEnabledState()
      if (disabled) {
        nameForeground = DisabledColor
        otherForeground = DisabledColor
      }
    }

    myNameComponent.horizontalTextPosition = SwingConstants.LEFT
    myNameComponent.foreground = nameForeground

    if (myRating != null) {
      myRating!!.foreground = otherForeground
    }
    if (myDownloads != null) {
      myDownloads!!.foreground = otherForeground
    }
    if (myVersion != null) {
      myVersion!!.foreground = otherForeground
    }
    if (myVendor != null) {
      myVendor!!.foreground = otherForeground
    }
  }

  fun updateErrors(errors: List<out HtmlChunk>) {
    val plugin = getDescriptorForActions()
    val hasErrors = errors.isNotEmpty() && !myIsNotFreeInFreeMode
    myHasErrors = hasErrors
    updateIcon(hasErrors, myModelFacade.isUninstalled(plugin.pluginId) || !isEnabledState() || !myIsAvailable)

    if (myAlignButton != null) {
      myAlignButton!!.isVisible = myRestartButton != null || myAfterUpdate
    }

    if (hasErrors) {
      val addListeners = myErrorComponent == null && myEventHandler != null

      if (myErrorPanel == null) {
        myErrorPanel = NonOpaquePanel()
        myLayout.addLineComponent(myErrorPanel!!)
      }

      if (myErrorComponent == null) {
        myErrorComponent = ErrorComponent()
        myErrorComponent!!.border = JBUI.Borders.emptyTop(if (myUseUnifiedRowLayout) 0 else 5)
        myErrorPanel!!.add(myErrorComponent, BorderLayout.CENTER)
      }

      myErrorComponent!!.setErrors(errors) { myModelFacade.enableRequiredPluginsAsync(plugin) }

      if (addListeners) {
        myEventHandler!!.addAll(myErrorPanel!!)
      }
    }
    else if (myErrorPanel != null) {
      myLayout.removeLineComponent(myErrorPanel!!)
      myErrorPanel = null
      myErrorComponent = null
    }

    if (myLicensePanel != null) {
      myLicensePanel!!.isVisible = !hasErrors && !myIsNotFreeInFreeMode
    }
    if (myUpdateLicensePanel != null) {
      myUpdateLicensePanel!!.isVisible = !hasErrors && !myIsNotFreeInFreeMode
    }
  }

  internal fun updateExpectedExplanations(explanations: List<@Nls String>) {
    myExpectedExplanations = if (myIsNotFreeInFreeMode) emptyList() else explanations.toList()
    val description = myExpectedExplanations.takeIf { it.isNotEmpty() }?.let {
      AccessibleContextUtil.joinAccessibleStrings(" ", *it.toTypedArray())
    }
    myEnableDisableButton?.accessibleContext?.accessibleDescription = description
    updateIcon(myHasErrors, myModelFacade.isUninstalled(getDescriptorForActions().pluginId) || !isEnabledState() || !myIsAvailable)
    updateColors(mySelection)
    revalidate()
    repaint()
  }

  internal fun getExpectedExplanations(): List<@Nls String> = myExpectedExplanations

  private fun createUnknownUpdateSourceWarningPanel(
    pluginUpdateSource: PluginUpdateSource?,
    installationState: PluginInstallationState?,
  ) {
    if (shouldHidePluginUpdateSourceUI(installationState)) {
      return
    }

    val pane = JBTextArea(IdeBundle.message("plugins.configurable.plugin.list.unknown.update.source.warning")).apply {
      lineWrap = true
      wrapStyleWord = true
      isEditable = false
      isOpaque = false
      background = null
      foreground = JBUI.CurrentTheme.Label.warningForeground()
      font = JBFont.label()
      border = JBUI.Borders.emptyTop(12)
      caret = EmptyCaret.INSTANCE
    }

    myLayout.addLineComponent(pane)
    myUnknownUpdateSourceWarningPane = pane
    updateUnknownUpdateSourceWarning(pluginUpdateSource == null)
  }

  internal fun updateUnknownUpdateSourceWarning(isUnknown: Boolean) {
    myIsUpdateSourceUnknown = isUnknown
    updateUnknownUpdateSourceWarning(
      isMissingUpdateSourceWarningEnabled = UiPluginManager.getInstance().isMissingUpdateSourceWarningEnabled(),
      isPluginUpdateAllowed = myModelFacade.isPluginUpdateAllowed(myPlugin.pluginId),
    )
  }

  internal fun updateUnknownUpdateSourceWarning(
    isMissingUpdateSourceWarningEnabled: Boolean,
    isPluginUpdateAllowed: Boolean,
  ) {
    val isVisible = when {
      !isMissingUpdateSourceWarningEnabled -> false
      !myIsUpdateSourceUnknown -> false
      !myPlugin.isUpdateable -> false
      myMarketplace && myInstalledDescriptorForMarketplace == null -> false
      !isPluginUpdateAllowed -> false
      else -> true
    }
    myUnknownUpdateSourceWarningPane?.isVisible = isVisible
  }

  /**
   * @deprecated use #updateErrors(List<? extends HtmlChunk>)
   */
  @Deprecated(forRemoval = true)
  fun updateErrors() {
    val plugin = getDescriptorForActions()
    if (myOnlyUpdateMode) {
      updateErrors(emptyList())
      updateExpectedExplanations(emptyList())
    }
    else {
      PluginModelAsyncOperationsExecutor.updateLoadingProblems(myUiCoroutineScope, myModelFacade.getModel().sessionId, plugin.pluginId) { res ->
        updateErrors(MyPluginModel.getErrors(res))
        updateExpectedExplanations(MyPluginModel.getExpectedExplanations(res))
      }
    }
  }

  private fun updatePlugin(descriptorForActions: PluginUiModel, updateDescriptor: PluginUiModel) {
    val operationUi = myOperationUi.captureContext(myUpdateButton!!)
    PluginModelAsyncOperationsExecutor.updatePlugin(
      myOperationLauncher,
      myModelFacade,
      descriptorForActions,
      updateDescriptor,
      myCustomizer,
      operationUi,
      updateDescriptor,
    )
  }

  private fun updateIcon(errors: Boolean, disabled: Boolean) {
    myIconComponent.icon = scalePluginIcon(myModelFacade.getIcon(myPlugin, false, errors, disabled || myExpectedExplanations.isNotEmpty()))
  }

  private fun scalePluginIcon(icon: Icon): Icon {
    return if (myPluginIconScale == 1.0f) icon else IconUtil.scale(icon, null, myPluginIconScale)
  }

  fun showProgress() {
    showProgress(true, readOnly = false)
  }

  internal fun showReadOnlyProgress() {
    showProgress(true, readOnly = true)
  }

  private fun showProgress(repaint: Boolean, readOnly: Boolean = false) {
    ThreadingAssertions.softAssertAwtOperationsThread()

    if (successfullyFinishedOnce) return
    if (myIndicator != null) {
      if (!readOnly && myIndicatorReadOnly) {
        PluginModelFacade.addProgress(getDescriptorForActions(), myIndicator!!)
        myIndicatorReadOnly = false
      }
      return
    }
    myIndicator = AbstractProgressIndicatorExBase()
    myIndicatorReadOnly = readOnly
    myLayout.setProgressComponent(object : AsyncProcessIcon("PluginListComponentIconProgress") {
      override fun getBaseline(width: Int, height: Int): Int {
        return (height * 0.85).toInt()
      }

      override fun removeNotify() {
        super.removeNotify()
        if (!isDisposed()) {
          dispose()
        }
      }
    })

    if (!readOnly) {
      PluginModelFacade.addProgress(getDescriptorForActions(), myIndicator!!)
    }

    if (repaint) {
      fullRepaint()
    }
  }

  fun hideProgress() {
    if (successfullyFinishedOnce) return
    myIndicator = null
    myIndicatorReadOnly = false
    myLayout.removeProgressComponent()
  }

  fun pluginInstalled(success: Boolean, restartRequired: Boolean, installedPlugin: PluginUiModel?) {
    if (success) {
      successfullyFinishedOnce = true
      if (myUpdateDescriptor != null) {
        myUpdateDescriptor = null
      }
      if (restartRequired) {
        enableRestart()
      }
      else {
        val installButton = myInstallButton
        val unifiedMarketplace = myMarketplace && myUseUnifiedRowLayout
        if (installButton != null) {
          installButton.setEnabled(false, IdeBundle.message("plugin.status.installed"))
          if (installButton.isVisible && (installedPlugin != null || !unifiedMarketplace)) {
            myInstalledDescriptorForMarketplace = installedPlugin
            if (installedPlugin != null) {
              if (myMarketplace) {
                setVersionLabelState(myVersion!!, installedPlugin.version, installedPlugin.isBundledUpdate)
                myVersion!!.isVisible = true
                if (!unifiedMarketplace) {
                  installButton.isVisible = false
                  myEnableDisableButton!!.isVisible = true
                  updateEnabledStateUI()
                  fullRepaint()
                  return
                }
              }
              else {
                myPlugin = installedPlugin
                myInstalledDescriptorForMarketplace = null
                updateButtons(installedPlugin, PluginInstallationState(true, PluginStatus.INSTALLED_WITHOUT_RESTART))
                return
              }
            }
          }
          if (unifiedMarketplace) {
            installButton.isVisible = myUpdateButton?.isVisible != true && !isRestartEnabled()
          }
        }
        if (myUpdateButton != null) {
          myUpdateButton!!.isEnabled = false
          myUpdateButton!!.text = IdeBundle.message("plugin.status.installed")
          myAfterUpdate = true
        }
        if (myInstallButton == null && myUpdateButton == null) {
          addInstalledStatusButton("plugins.configurable.installed")
        }
        if (myEnableDisableButton != null) {
          myLayout.removeButtonComponent(myEnableDisableButton!!)
          myEnableDisableButton = null
          updateExpectedExplanations(emptyList())

          if (myAlignButton != null) {
            myAlignButton!!.isVisible = true
          }
        }
      }
    }

    fullRepaint()
  }

  private fun addInstalledStatusButton(key: String) {
    if (myRestartButton != null && myRestartButton!!.isVisible) {
      return
    }
    myInstallButton = createInstallButton()
    myLayout.addButtonComponent(myInstallButton!!)
    myInstallButton!!.isVisible = true
    myInstallButton!!.setEnabled(false, IdeBundle.message(key))
  }

  fun clearProgress() {
    myIndicator = null
    myIndicatorReadOnly = false
  }

  fun enableRestart() {
    removeButtons(true)
  }

  private fun removeButtons(showRestart: Boolean) {
    if (myInstallButton != null) {
      myLayout.removeButtonComponent(myInstallButton!!)
      myInstallButton = null
    }
    if (myUpdateButton != null) {
      myLayout.removeButtonComponent(myUpdateButton!!)
      myUpdateButton = null
    }
    if (myEnableDisableButton != null) {
      myLayout.removeButtonComponent(myEnableDisableButton!!)
      myEnableDisableButton = null
    }
    if (myIsAvailable && showRestart && myRestartButton == null) {
      myRestartButton = RestartButton(myModelFacade, myUseSecondaryButtons)
      myLayout.addButtonComponent(myRestartButton!!, 0)
    }
    if (myAlignButton != null) {
      myAlignButton!!.isVisible = true
    }

    try {
      getListPluginComponentCustomizer().processRemoveButtons(this)
    }
    catch (e: Exception) {
      LOG.error("Error while customizing remove buttons", e)
    }
  }

  fun updateButtons(installedPlugin: PluginUiModel?, state: PluginInstallationState?) {
    if (myIsAvailable) {
      removeButtons(false)
      if (myRestartButton != null) {
        myLayout.removeButtonComponent(myRestartButton!!)
        myRestartButton = null
      }
      if (myAlignButton != null) {
        myLayout.removeButtonComponent(myAlignButton!!)
        myAlignButton = null
      }
      myAfterUpdate = false
      createButtons(installedPlugin, state)
      if (myUpdateDescriptor != null) {
        setUpdateDescriptor(myUpdateDescriptor)
      }
      doUpdateEnabledState()
    }
  }

  fun updateEnabledState() {
    if (myMarketplace && myInstalledDescriptorForMarketplace == null) {
      return
    }
    doUpdateEnabledState()
  }

  @Suppress("removal")
  private fun doUpdateEnabledState() {
    if (!myModelFacade.isUninstalled(getDescriptorForActions().pluginId)) {
      updateEnabledStateUI()
    }
    updateErrors()
    setSelection(mySelection, false)

    try {
      getListPluginComponentCustomizer().processUpdateEnabledState(this)
    }
    catch (e: Exception) {
      LOG.error("Error while customizing enabled state", e)
    }
  }

  private fun updateEnabledStateUI() {
    myEnableDisableButton?.isSelected = myModelFacade.isEnabled(getDescriptorForActions()) && !myIsNotFreeInFreeMode
  }

  fun updateAfterUninstall(needRestartForUninstall: Boolean, pluginInstallationState: PluginInstallationState) {
    myModelFacade.addUninstalled(getDescriptorForActions().pluginId)
    updateColors(mySelection)
    removeButtons(needRestartForUninstall)

    if (!needRestartForUninstall &&
        pluginInstallationState.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART &&
        (myRestartButton == null || !myRestartButton!!.isVisible)) {
      myInstallButton = createInstallButton()
      myLayout.addButtonComponent(myInstallButton!!)
      myInstallButton!!.setEnabled(false, IdeBundle.message("plugins.configurable.uninstalled"))
    }
    fullRepaint()
  }

  fun updatePlugin() {
    if ((!myMarketplace || myInstalledDescriptorForMarketplace == null) &&
        myUpdateButton != null && myUpdateButton!!.isVisible && myUpdateButton!!.isEnabled) {
      myUpdateButton!!.doClick()
    }
  }

  private fun isEnabledState(): Boolean {
    return myModelFacade.isEnabled(getDescriptorForActions()) && !myIsNotFreeInFreeMode

  }

  fun isMarketplace(): Boolean {
    return myMarketplace
  }

  fun isNotFreeInFreeMode(): Boolean {
    return myIsNotFreeInFreeMode
  }

  fun isDisableAllowed(): Boolean {
    return myIsDisableAllowed
  }

  fun isRestartEnabled(): Boolean {
    return myRestartButton != null && myRestartButton!!.isVisible
  }

  fun isUpdatedWithoutRestart(): Boolean {
    return myUpdateButton != null && myUpdateButton!!.isVisible && !myUpdateButton!!.isEnabled
  }

  fun underProgress(): Boolean {
    return myIndicator != null
  }

  fun close() {
    if (myClosed) return
    myClosed = true

    if (myIndicator != null && !myIndicatorReadOnly) {
      PluginModelFacade.removeProgress(getDescriptorForActions(), myIndicator!!)
    }
    myIndicator = null
    myIndicatorReadOnly = false
    myModelFacade.removeComponent(this)
    myOperationUi.detach()
    myUiCoroutineScope.cancel()
  }

  fun createPopupMenu(group: DefaultActionGroup, selection: List<ListPluginComponent>) {
    if (selection.isEmpty()) {
      return
    }

    if (!myIsAvailable) {
      return
    }

    if (myOnlyUpdateMode) {
      return
    }

    for (component in selection) {
      if (myModelFacade.isPluginInstallingOrUpdating(component.myPlugin) || component.myAfterUpdate) {
        return
      }
    }

    var restart = true
    for (component in selection) {
      if (component.myRestartButton == null) {
        restart = false
        break
      }
    }
    if (restart) {
      group.add(ButtonAnAction(selection[0].myRestartButton!!))
      return
    }

    val size = selection.size
    var getDescriptorFunction = true

    if (myMarketplace) {
      val installButtons = arrayOfNulls<JButton>(size)
      var installCount = 0
      var installedCount = 0

      for (i in 0 until size) {
        val component = selection[i]
        val button = component.myInstallButton
        if (button != null && button.isVisible && button.isEnabled) {
          installButtons[i] = button
          installCount++
        }
        else if (component.myInstalledDescriptorForMarketplace != null) {
          installedCount++
        }
        else {
          return
        }
      }

      if (installCount == size) {
        // Report context menu and Enter activations with different button types. Keep the button listeners through doClick().
        group.add(DumbAwareAction.create(installButtons[0]!!.text) { event ->
          val buttonType = if (event.isFromContextMenu) PluginManagerButtonType.CONTEXT_MENU else PluginManagerButtonType.DEFAULT
          selection.forEach { component -> component.clickInstallButton(buttonType) }
        }.apply { shortcutSet = CommonShortcuts.ENTER })
        return
      }
      if (installedCount != size) {
        return
      }

      getDescriptorFunction = false
    }

    var updateButtons: Array<JButton?>? = arrayOfNulls(size)

    for (i in 0 until size) {
      val button = selection[i].myUpdateButton
      if (button == null || !button.isVisible || !button.isEnabled) {
        updateButtons = null
        break
      }
      updateButtons!![i] = button
    }

    if (updateButtons != null) {
      group.add(ButtonAnAction(*updateButtons.requireNoNulls()))
      if (size > 1) {
        return
      }
    }

    val function: Function<ListPluginComponent, PluginUiModel> = if (getDescriptorFunction) {
      Function { it.getPluginModel() }
    }
    else {
      Function { it.getInstalledDescriptorForMarketplace()!! }
    }
    SelectionBasedPluginModelAction.addActionsTo(
      group,
      { action -> createEnableDisableAction(action, selection, function) },
      { createUninstallAction(selection.toMutableList(), function as Function<ListPluginComponent, PluginUiModel?>) },
    )
  }

  fun handleKeyAction(event: KeyEvent, selection: List<ListPluginComponent>) {
    if (selection.isEmpty()) {
      return
    }

    // If the focus is not on a ListPluginComponent, the focused component will handle the event.
    val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    if (event.keyCode == KeyEvent.VK_SPACE && focusOwner !is ListPluginComponent) {
      return
    }

    if (myOnlyUpdateMode) {
      if (event.keyCode == KeyEvent.VK_SPACE) {
        for (component in selection) {
          val checkBox = component.myChooseUpdateButton!!
          if (checkBox.isVisible) {
            checkBox.doClick()
          }
        }
      }
      return
    }

    for (component in selection) {
      if (myModelFacade.isPluginInstallingOrUpdating(component.myPlugin) || component.myAfterUpdate) {
        return
      }
    }

    var restart = true
    for (component in selection) {
      if (component.myRestartButton == null) {
        restart = false
        break
      }
    }

    var getDescriptorFunction = true
    val keyCode = event.keyCode
    if (myMarketplace) {
      if (keyCode == KeyEvent.VK_ENTER) {
        if (restart) {
          selection[0].myRestartButton!!.doClick()
        }

        var installCount = 0
        var installedCount = 0

        for (component in selection) {
          val button = component.myInstallButton
          if (button != null && button.isVisible && button.isEnabled) {
            installCount++
          }
          else if (component.myInstalledDescriptorForMarketplace != null) {
            installedCount++
          }
          else {
            return
          }
        }
        val size = selection.size
        if (installCount == size) {
          for (component in selection) {
            component.myInstallButton!!.doClick()
          }
          return
        }
        if (installedCount != size) {
          return
        }
        getDescriptorFunction = false
      }
      else if (keyCode == KeyEvent.VK_SPACE || keyCode == EventHandler.DELETE_CODE) {
        var installedCount = 0
        for (component in selection) {
          if (component.myInstalledDescriptorForMarketplace != null) {
            installedCount++
          }
          else {
            return
          }
        }
        if (installedCount != selection.size) {
          return
        }
        getDescriptorFunction = false
      }
      else {
        return
      }
    }

    var update = true
    for (component in selection) {
      val button = component.myUpdateButton
      if (button == null || !button.isVisible || !button.isEnabled) {
        update = false
        break
      }
    }

    if (keyCode == KeyEvent.VK_ENTER) {
      if (restart) {
        selection[0].myRestartButton!!.doClick()
      }
      else if (update) {
        for (component in selection) {
          component.myUpdateButton!!.doClick()
        }
      }
    }
    else if (!restart && !update) {
      val function: Function<ListPluginComponent, PluginUiModel> = if (getDescriptorFunction) {
        Function { it.getPluginModel() }
      }
      else {
        Function { it.getInstalledDescriptorForMarketplace()!! }
      }

      val action: DumbAwareAction = if (keyCode == KeyEvent.VK_SPACE && event.modifiersEx == 0) {
        createEnableDisableAction(getEnableDisableAction(selection), selection, function)
      }
      else if (keyCode == EventHandler.DELETE_CODE) {
        createUninstallAction(selection.toMutableList(), function as Function<ListPluginComponent, PluginUiModel?>)
      }
      else {
        return
      }

      ActionManager.getInstance().tryToExecute(action, event, this, ActionPlaces.UNKNOWN, true)
    }
  }

  private fun fullRepaint() {
    val parent = parent!!
    parent.doLayout()
    parent.revalidate()
    parent.repaint()
  }

  @Deprecated
  fun getPluginDescriptor(): IdeaPluginDescriptor {
    return myPlugin.getDescriptor()
  }

  fun getPluginModel(): PluginUiModel {
    return myPlugin
  }

  fun getInstalledDescriptorForMarketplace(): PluginUiModel? {
    return myInstalledDescriptorForMarketplace
  }

  fun getUpdatePluginDescriptor(): PluginUiModel? {
    return if (myUpdateDescriptor != null) myUpdateDescriptor else null
  }

  internal fun getUpdateActionDescriptors(): Pair<PluginUiModel, PluginUiModel>? {
    return myUpdateDescriptor?.let { getDescriptorForActions() to it }
  }

  fun getDescriptorForActions(): PluginUiModel {
    return if (!myMarketplace || myInstalledDescriptorForMarketplace == null) myPlugin else myInstalledDescriptorForMarketplace!!
  }

  fun setPluginModel(pluginModel: PluginUiModel) {
    myPlugin = pluginModel
  }

  @Synchronized
  fun getInstalledPluginMarketplaceModel(): PluginUiModel? {
    return myInstalledPluginMarketplaceNode
  }

  @Synchronized
  fun setInstalledPluginMarketplaceModel(model: PluginUiModel) {
    myInstalledPluginMarketplaceNode = model
  }

  fun getUiCoroutineScope(): CoroutineScope {
    return myUiCoroutineScope
  }

  fun getModelFacade(): PluginModelFacade {
    return myModelFacade
  }

  fun getCustomizer(): PluginManagerCustomizer? {
    return myCustomizer
  }

  private fun getEnableDisableAction(selection: List<out ListPluginComponent>): PluginEnableDisableAction {
    val iterator = selection.iterator()
    val isGloballyEnabledGenerator = BooleanSupplier {
      myModelFacade.getState(iterator.next().getPluginModel()) == PluginEnabledState.ENABLED
    }

    val firstDisabled = !isGloballyEnabledGenerator.asBoolean
    while (iterator.hasNext()) {
      if (firstDisabled == isGloballyEnabledGenerator.asBoolean) {
        return PluginEnableDisableAction.ENABLE_GLOBALLY
      }
    }

    return PluginEnableDisableAction.globally(firstDisabled)
  }

  private fun createEnableDisableAction(
    action: PluginEnableDisableAction,
    selection: List<out ListPluginComponent>,
    function: Function<ListPluginComponent, PluginUiModel>,
  ): SelectionBasedPluginModelAction.EnableDisableAction<ListPluginComponent> {
    var model = myModelFacade
    if (myIsNotFreeInFreeMode) {
      model = object : PluginModelFacade(model.getModel()) {
        override fun getState(model: PluginUiModel): PluginEnabledState {
          if (model == function.apply(this@ListPluginComponent)) {
            return PluginEnabledState.DISABLED
          }
          return super.getState(model)
        }
      }
    }

    return SelectionBasedPluginModelAction.EnableDisableAction(model, action, true, selection, function) {
    }
  }

  private fun createUninstallAction(
    selection: MutableList<ListPluginComponent>,
    function: Function<ListPluginComponent, PluginUiModel?>,
  ): UninstallAction<ListPluginComponent> {
    return UninstallAction(myOperationLauncher, myModelFacade, true, myOperationUi, selection, function)
  }

  fun getFocusableComponents(): List<JComponent> {
    val components: MutableList<JComponent> = ArrayList()
    if (UIUtil.isFocusable(myLayout.myCheckBoxComponent)) {
      components.add(myLayout.myCheckBoxComponent!!)
    }
    components.addAll(ContainerUtil.filter(myLayout.myButtonComponents, UIUtil::isFocusable))
    return components
  }

  class ButtonAnAction(vararg buttons: JButton) : DumbAwareAction(buttons[0].text) {
    private val myButtons: Array<out JButton> = buttons

    init {
      shortcutSet = CommonShortcuts.ENTER
    }

    override fun actionPerformed(e: AnActionEvent) {
      for (button in myButtons) {
        button.doClick()
      }
    }
  }

  private inner class PluginIdUiInspectorContextProvider : UiInspectorContextProvider {
    override fun getUiInspectorContext(): List<PropertyBean> {
      return getUiInspectorContextFor(myPlugin)
    }
  }

  private fun applyRowButtonBorder(component: JComponent) {
    if (!myUseSecondaryButtons || component !is JButton || component.getClientProperty("JButton.borderColor") != null) return
    val borderColor = UIManager.getColor("Plugins.List.Button.borderColor") ?: return
    component.putClientProperty("JButton.borderColor", borderColor)
  }

  private inner class BaselineLayout : AbstractLayoutManager() {
    private val myHGap: JBValue = JBValue.Float(
      if (myUseCompactUnifiedRowLayout || myUseUnifiedRowLayout) unifiedMetrics.iconGap.toFloat() else 10f,
    )
    private val myHOffset: JBValue = JBValue.Float(8f)
    private val myButtonOffset: JBValue = JBValue.Float(if (myUseUnifiedRowLayout) 2f else 6f)
    private val myUnifiedControlTrailingOffset: JBValue = JBValue.Float(4f)
    private val myUnifiedLineGap: JBValue = JBValue.Float(unifiedMetrics.textGap.toFloat())
    private val myUnifiedControlSlotHeight: JBValue = JBValue.Float(if (myUseCompactUnifiedRowLayout) 32f else 40f)
    private val myUnifiedRowCoreHeight: JBValue = JBValue.Float(unifiedMetrics.coreHeight.toFloat())

    var myIconComponent: JComponent? = null
      private set
    var myNameComponent: JLabel? = null
      private set
    private var myProgressComponent: JComponent? = null
    var myTagComponent: JComponent? = null
      private set
    var myCheckBoxComponent: JComponent? = null
      private set
    val myButtonComponents: MutableList<JComponent> = ArrayList()
    private val myLineComponents: MutableList<JComponent> = ArrayList()
    private var myButtonEnableStates: BooleanArray? = null

    override fun preferredLayoutSize(parent: Container): Dimension {
      val result = Dimension(myNameComponent!!.preferredSize)

      if (myProgressComponent == null) {
        if (myCheckBoxComponent?.isVisible == true) {
          val size = myCheckBoxComponent!!.preferredSize
          result.width += size.width + myHOffset.get()
          result.height = Math.max(result.height, size.height)
        }

        if (myTagComponent != null) {
          val size = myTagComponent!!.preferredSize
          result.width += size.width + 2 * myHOffset.get()
          result.height = Math.max(result.height, size.height)
        }

        val count = myButtonComponents.size
        if (count > 0) {
          var visibleCount = 0

          for (component in myButtonComponents) {
            if (component.isVisible) {
              val size = component.preferredSize
              result.width += size.width
              result.height = Math.max(result.height, size.height)
              visibleCount++
            }
          }

          if (visibleCount > 0) {
            result.width += myHOffset.get()
            result.width += (visibleCount - 1) * myButtonOffset.get()
          }
        }
      }
      else {
        val size = myProgressComponent!!.preferredSize
        result.width += myHOffset.get() + size.width
        result.height = Math.max(result.height, size.height)
      }

      for (component in myLineComponents) {
        if (component.isVisible) {
          val size = component.preferredSize
          result.width = Math.max(result.width, size.width)
          if (!myUseUnifiedRowLayout) {
            result.height += size.height
          }
        }
      }

      val iconSize = myIconComponent!!.preferredSize
      result.width += iconSize.width + myHGap.get()
      result.height = if (myUseUnifiedRowLayout) {
        maxOf(myUnifiedRowCoreHeight.get(), iconSize.height, unifiedContentHeight(), unifiedControlHeight())
      }
      else {
        maxOf(result.height, iconSize.height)
      }

      JBInsets.addTo(result, insets)
      return result
    }

    override fun layoutContainer(parent: Container) {
      val insets = insets
      var x = insets.left
      var y = insets.top

      if (myProgressComponent == null && myCheckBoxComponent?.isVisible == true) {
        val size = myCheckBoxComponent!!.preferredSize
        val checkBoxY = if (myUseUnifiedRowLayout) {
          insets.top + (maxOf(myUnifiedControlSlotHeight.get(), size.height) - size.height) / 2
        }
        else {
          (parent.height - size.height) / 2
        }
        myCheckBoxComponent!!.setBounds(x, checkBoxY, size.width, size.height)
        x += size.width + myHGap.get()
      }

      val iconSize = myIconComponent!!.preferredSize
      myIconComponent!!.setBounds(x, y, iconSize.width, iconSize.height)
      x += iconSize.width + myHGap.get()
      if (!myUseUnifiedRowLayout) {
        y += JBUIScale.scale(2)
      }

      val width20 = JBUIScale.scale(20)
      val calcNameWidth = Math.max(width20, calculateNameWidth())
      val nameSize = myNameComponent!!.preferredSize
      val baseline = y + myNameComponent!!.getBaseline(nameSize.width, nameSize.height)

      myNameComponent!!.toolTipText = if (calcNameWidth < nameSize.width) myNameComponent!!.text else null
      nameSize.width = Math.min(nameSize.width, calcNameWidth)
      myNameComponent!!.setBounds(x, y, nameSize.width, nameSize.height)
      y += nameSize.height

      val width = width

      if (myProgressComponent == null) {
        var nextX = x + nameSize.width + myHOffset.get()

        if (myTagComponent != null) {
          val size = myTagComponent!!.preferredSize
          if (myUseBadgeTags) {
            val nameBounds = myNameComponent!!.bounds
            myTagComponent!!.setBounds(nextX, nameBounds.y + (nameBounds.height - size.height) / 2, size.width, size.height)
          }
          else {
            setBaselineBounds(nextX, baseline, myTagComponent!!, size)
          }
          nextX += size.width
        }

        var lastX = unifiedControlRight()

        if (calcNameWidth > width20) {
          for (component in myButtonComponents.asReversed()) {
            if (!component.isVisible) {
              continue
            }
            val size = component.preferredSize
            lastX -= size.width
            setActionBounds(lastX, baseline, component, size)
            lastX -= myButtonOffset.get()
          }
        }
        else {
          for (component in myButtonComponents) {
            if (component.isVisible) {
              val size = component.preferredSize
              setActionBounds(nextX, baseline, component, size)
              nextX += size.width + myButtonOffset.get()
            }
          }
        }
      }
      else {
        val size = myProgressComponent!!.preferredSize
        setActionBounds(unifiedControlRight() - size.width, baseline, myProgressComponent!!, size)
      }

      val contentLineWidth = if (myUseUnifiedRowLayout) {
        maxOf(0, unifiedContentRight() - x)
      }
      else {
        width - x - insets.right
      }
      if (myUseUnifiedRowLayout) {
        y = insets.top + unifiedFirstLineHeight()
      }

      for (component in myLineComponents) {
        if (component.isVisible) {
          val lineHeight = component.preferredSize.height
          if (myUseUnifiedRowLayout) {
            if (lineHeight <= 0) continue
            y += myUnifiedLineGap.get()
          }
          val lineWidth = if (myUseUnifiedRowLayout && component === myErrorPanel) {
            maxOf(0, unifiedControlRight() - x)
          }
          else {
            contentLineWidth
          }
          component.setBounds(x, y, lineWidth, lineHeight)
          y += lineHeight
        }
      }
    }

    private fun unifiedFirstLineHeight(): Int {
      val nameHeight = myNameComponent!!.preferredSize.height
      val tagHeight = myTagComponent?.takeIf(Component::isVisible)?.preferredSize?.height ?: 0
      return maxOf(nameHeight, tagHeight)
    }

    private fun unifiedContentHeight(): Int {
      var result = unifiedFirstLineHeight()
      for (component in myLineComponents) {
        if (!component.isVisible) continue
        val lineHeight = component.preferredSize.height
        if (lineHeight <= 0) continue
        result += myUnifiedLineGap.get() + lineHeight
      }
      return result
    }

    private fun unifiedControlHeight(): Int {
      var result = 0
      fun include(component: JComponent?) {
        if (component != null && component.isVisible) {
          result = maxOf(result, component.preferredSize.height)
        }
      }

      include(myCheckBoxComponent)
      include(myProgressComponent)
      myButtonComponents.forEach(::include)
      return if (result == 0) 0 else maxOf(result, myUnifiedControlSlotHeight.get())
    }

    private fun calculateNameWidth(): Int {
      val insets = insets
      if (myUseUnifiedRowLayout) {
        var width = unifiedContentRight() - unifiedContentLeft()
        if (myTagComponent != null) {
          width -= myTagComponent!!.preferredSize.width + 2 * myHOffset.get()
        }
        return width
      }

      var width = width - insets.left - insets.right - myIconComponent!!.preferredSize.width - myHGap.get()

      if (myProgressComponent != null) {
        return width - myProgressComponent!!.preferredSize.width - myHOffset.get()
      }

      if (myCheckBoxComponent?.isVisible == true) {
        width -= myCheckBoxComponent!!.preferredSize.width + myHOffset.get()
      }

      if (myTagComponent != null) {
        width -= myTagComponent!!.preferredSize.width + 2 * myHOffset.get()
      }

      var visibleCount = 0
      for (component in myButtonComponents) {
        if (component.isVisible) {
          width -= component.preferredSize.width
          visibleCount++
        }
      }
      width -= myButtonOffset.get() * (visibleCount - 1)
      if (visibleCount > 0) {
        width -= myHOffset.get()
      }

      return width
    }

    private fun unifiedContentLeft(): Int {
      var left = insets.left
      if (myProgressComponent == null && myCheckBoxComponent != null) {
        left += myCheckBoxComponent!!.preferredSize.width + myHGap.get()
      }
      return left + myIconComponent!!.preferredSize.width + myHGap.get()
    }

    private fun unifiedContentRight(): Int {
      val right = width - insets.right
      if (myProgressComponent != null) {
        return unifiedControlRight() - myProgressComponent!!.preferredSize.width - myHOffset.get()
      }

      var controlsWidth = 0
      var visibleCount = 0
      for (component in myButtonComponents) {
        if (component.isVisible) {
          controlsWidth += component.preferredSize.width
          visibleCount++
        }
      }
      if (visibleCount == 0) return right

      controlsWidth += myButtonOffset.get() * (visibleCount - 1)
      return unifiedControlRight() - controlsWidth - myHOffset.get()
    }

    private fun unifiedControlRight(): Int {
      return width - insets.right + if (myUseUnifiedRowLayout) myUnifiedControlTrailingOffset.get() else 0
    }

    private fun setBaselineBounds(x: Int, y: Int, component: Component, size: Dimension) {
      when (component) {
        is ActionToolbar -> component.setBounds(x, insets.top - JBUI.scale(1), size.width, size.height)
        is OnOffButton -> {
          val nameBounds = myNameComponent!!.bounds
          component.setBounds(x, nameBounds.y + (nameBounds.height - size.height) / 2, size.width, size.height)
        }
        else -> component.setBounds(x, y - component.getBaseline(size.width, size.height), size.width, size.height)
      }
    }

    private fun setActionBounds(x: Int, baseline: Int, component: JComponent, size: Dimension) {
      if (myUseUnifiedRowLayout) {
        val slotHeight = maxOf(myUnifiedControlSlotHeight.get(), size.height)
        component.setBounds(x, insets.top + (slotHeight - size.height) / 2, size.width, size.height)
      }
      else {
        setBaselineBounds(x, baseline, component, size)
      }
    }

    fun setIconComponent(iconComponent: JComponent) {
      assert(myIconComponent == null)
      myIconComponent = iconComponent
      add(iconComponent)
    }

    fun setNameComponent(nameComponent: JLabel) {
      assert(myNameComponent == null)
      myNameComponent = nameComponent
      add(nameComponent)
    }

    fun setTagComponent(component: JComponent) {
      assert(myTagComponent == null)
      myTagComponent = component
      add(component)
    }

    fun addLineComponent(component: JComponent) {
      myLineComponents.add(component)
      add(component)
    }

    fun removeLineComponent(component: JComponent) {
      myLineComponents.remove(component)
      remove(component)
    }

    fun addButtonComponent(component: JComponent) {
      addButtonComponent(component, -1)
    }

    fun addButtonComponent(component: JComponent, index: Int) {
      applyRowButtonBorder(component)
      if (myButtonComponents.isEmpty() || index == -1) {
        myButtonComponents.add(component)
      }
      else {
        myButtonComponents.add(index, component)
      }
      add(component)
      updateVisibleOther()
    }

    fun removeButtonComponent(component: JComponent) {
      myButtonComponents.remove(component)
      remove(component)
      updateVisibleOther()
    }

    fun setCheckBoxComponent(checkBoxComponent: JComponent) {
      assert(myCheckBoxComponent == null)
      myCheckBoxComponent = checkBoxComponent
      add(checkBoxComponent)
      doLayout()
    }

    fun setProgressComponent(progressComponent: JComponent) {
      if (myProgressComponent != null) {
        remove(myProgressComponent)
      }
      myProgressComponent = progressComponent
      add(progressComponent)

      if (myEventHandler != null) {
        myEventHandler!!.addAll(progressComponent)
        myEventHandler!!.updateHover(this@ListPluginComponent)
      }

      setVisibleOther(false)
      doLayout()
    }

    fun removeProgressComponent() {
      if (myProgressComponent == null) {
        return
      }

      remove(myProgressComponent)
      myProgressComponent = null

      setVisibleOther(true)
      doLayout()
    }

    private fun updateVisibleOther() {
      if (myProgressComponent != null) {
        myButtonEnableStates = null
        setVisibleOther(false)
      }
    }

    private fun setVisibleOther(value: Boolean) {
      if (myTagComponent != null) {
        myTagComponent!!.isVisible = value
      }

      if (myButtonComponents.isEmpty()) {
        return
      }
      if (value) {
        assert(myButtonEnableStates != null && myButtonEnableStates!!.size == myButtonComponents.size)

        for (i in myButtonComponents.indices) {
          myButtonComponents[i].isVisible = myButtonEnableStates!![i]
        }
        myButtonEnableStates = null
      }
      else {
        assert(myButtonEnableStates == null)
        myButtonEnableStates = BooleanArray(myButtonComponents.size)

        for (i in myButtonComponents.indices) {
          val component = myButtonComponents[i]
          myButtonEnableStates!![i] = component.isVisible
          component.isVisible = false
        }
      }
    }
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = AccessibleListPluginComponent()
    }
    return accessibleContext
  }

  protected inner class AccessibleListPluginComponent : AccessibleJComponent() {
    override fun getAccessibleRole(): AccessibleRole {
      return AccessibilityUtils.GROUPED_ELEMENTS
    }

    override fun getAccessibleDescription(): String {
      val description = StringJoiner(", ")

      if (isNotNullAndVisible(myRestartButton)) {
        description.add(IdeBundle.message("plugins.configurable.list.component.accessible.description.restart.pending"))
      }

      if (isNotNullAndVisible(myUpdateButton)) {
        if (myUpdateButton!!.isEnabled) {
          description.add(IdeBundle.message("plugins.configurable.list.component.accessible.description.update.available"))
        }
        else {
          // Disabled but visible Update button contains update result text.
          description.add(myUpdateButton!!.text)
        }
      }

      if (isNotNullAndVisible(myEnableDisableButton)) {
        val key = if (myEnableDisableButton!!.isSelected) "plugins.configurable.enabled" else "plugins.configurable.disabled"
        description.add(IdeBundle.message(key))
      }

      myExpectedExplanations.forEach(description::add)

      if (isNotNullAndVisible(myInstallButton)) {
        val isDefaultText = IdeBundle.message("action.AnActionButton.text.install") == myInstallButton!!.text
        if (myInstallButton!!.isEnabled && isDefaultText) {
          description.add(IdeBundle.message("plugins.configurable.list.component.accessible.description.install.available"))
        }
        else if (!myInstallButton!!.isEnabled && !isDefaultText) {
          // Install button contains status text when it is disabled and its text is not default.
          // Disabled buttons are not focusable, so this information can be missed by screen reader users.
          description.add(myInstallButton!!.text)
        }
      }

      if (isNotNullAndVisible(myLayout.myTagComponent) && myLayout.myTagComponent is TagComponent) {
        description.add((myLayout.myTagComponent as TagComponent).getText())
      }

      if (isNotNullAndVisible(myDownloads)) {
        description.add(IdeBundle.message("plugins.configurable.list.component.accessible.description.0.downloads", myDownloads!!.text))
      }

      if (isNotNullAndVisible(myRating)) {
        description.add(IdeBundle.message("plugins.configurable.list.component.accessible.description.0.stars", myRating!!.text))
      }

      if (isNotNullAndVisible(myVersion)) {
        description.add(myVersion!!.text)
      }

      if (isNotNullAndVisible(myVendor)) {
        description.add(myVendor!!.text)
      }

      if (isNotNullAndVisible(myErrorComponent)) {
        try {
          val myErrorComponent = myErrorComponent!!
          description.add(myErrorComponent.document.getText(0, myErrorComponent.document.length))
        }
        catch (_: BadLocationException) {
        }
      }

      withNonNullAndVisible(myUnknownUpdateSourceWarningPane) {
        description.add(it.getText())
      }

      //noinspection HardCodedStringLiteral
      return description.toString()
    }

    private fun isNotNullAndVisible(component: JComponent?): Boolean {
      return component != null && component.isVisible
    }

    private fun <T : JComponent> withNonNullAndVisible(component: T?, block: (T) -> Unit) {
      if (component != null && component.isVisible) block(component)
    }
  }

  companion object {
    internal fun createRenderKey(
      pluginModelFacade: PluginModelFacade,
      plugin: PluginUiModel,
      group: PluginsGroup,
      listModel: ListPluginModel,
      marketplace: Boolean,
    ): PluginRowRenderKey {
      val installedPlugin = listModel.installedModels[plugin.pluginId]
      val installationState = listModel.getPluginInstallationState(plugin.pluginId)
      val restrictedByProduct = UiPluginManager.getInstance()
        .isPluginRequiresUltimateButItIsDisabled(pluginModelFacade.getModel().sessionId, plugin.pluginId)
      val pluginManagerCustomizerClassName = if (UiPluginManager.isCombinedPluginManagerEnabled()) {
        PluginManagerCustomizer.getInstance()?.javaClass?.name
      }
      else {
        null
      }
      return createRenderKey(
        plugin = plugin,
        installedPlugin = installedPlugin,
        installationState = installationState,
        groupType = group.type,
        marketplace = marketplace,
        pluginEnabled = !pluginModelFacade.getState(plugin).isDisabled,
        restrictedByProduct = restrictedByProduct,
        listCustomizerClassName = getListPluginComponentCustomizer().javaClass.name,
        pluginManagerCustomizerClassName = pluginManagerCustomizerClassName,
      )
    }

    internal fun createRenderKey(
      plugin: PluginUiModel,
      installedPlugin: PluginUiModel?,
      installationState: PluginInstallationState,
      groupType: PluginsGroupType,
      marketplace: Boolean,
      pluginEnabled: Boolean,
      restrictedByProduct: Boolean,
      listCustomizerClassName: String,
      pluginManagerCustomizerClassName: String?,
      preparedUpdate: PluginPreparedUpdateState? = null,
    ): PluginRowRenderKey {
      val compatible = !plugin.isIncompatibleWithCurrentPlatform
      val available = (compatible || installationState.fullyInstalled && pluginEnabled) && plugin.canBeEnabled

      @Suppress("HardCodedStringLiteral")
      val tags = if (restrictedByProduct) {
        listOf(if (PlatformUtils.isPyCharmPro()) Tags.Pro.name else Tags.Ultimate.name)
      }
      else {
        plugin.calculateTags().toList()
      }
      val versionModel = if (marketplace) installedPlugin else plugin
      val version = versionModel?.version?.takeUnless(StringUtil::isEmptyOrSpaces)
      val vendor = if (plugin.isBundled) null
      else {
        StringUtil.defaultIfEmpty(Strings.trim(plugin.vendor), Strings.trim(plugin.organization))
          ?.takeUnless(StringUtil::isEmptyOrSpaces)
      }

      return PluginRowRenderKey(
        pluginId = plugin.pluginId,
        groupType = groupType,
        marketplace = marketplace,
        name = plugin.name,
        tags = tags,
        downloads = if (marketplace) plugin.presentableDownloads() else null,
        rating = if (marketplace) plugin.presentableRating() else null,
        installedCounterpartPresent = installedPlugin != null,
        version = version,
        versionIsBundledUpdate = !marketplace && versionModel?.isBundledUpdate == true,
        vendor = vendor,
        licenseProductCode = if (!marketplace && !plugin.isBundled) plugin.productCode else null,
        licenseOptional = !marketplace && !plugin.isBundled && plugin.isLicenseOptional,
        bundled = plugin.isBundled,
        requiresUpgrade = plugin.requiresUpgrade,
        compatible = compatible,
        available = available,
        disableAllowed = plugin.isDisableAllowed && !restrictedByProduct,
        restrictedByProduct = restrictedByProduct,
        listCustomizerClassName = listCustomizerClassName,
        pluginManagerCustomizerClassName = pluginManagerCustomizerClassName,
        preparedUpdate = preparedUpdate,
      )
    }

    @JvmField
    val DisabledColor: Color = JBColor.namedColor("Plugins.disabledForeground", JBColor(0xB1B1B1, 0x696969))

    @JvmField
    val GRAY_COLOR: Color = JBColor.namedColor("Label.infoForeground", JBColor(Gray._120, Gray._135))

    @JvmField
    val SELECTION_COLOR: Color = JBColor.namedColor("Plugins.lightSelectionBackground", JBColor(0xEDF6FE, 0x464A4D))

    @JvmField
    val HOVER_COLOR: Color = JBColor.namedColor("Plugins.hoverBackground", JBColor(0xEDF6FE, 0x464A4D))

    private val LOG: Logger = Logger.getInstance(ListPluginComponent::class.java)
    private val HANDLE_FOCUS_ON_SELECTION: Ref<Boolean> = Ref(true)

    private fun scrollToVisible(parent: JComponent, bounds: Rectangle) {
      if (!parent.visibleRect.contains(bounds)) {
        parent.scrollRectToVisible(bounds)
      }
    }

    private fun createEnableDisableButton(listener: ActionListener, useToggle: Boolean): JToggleButton {
      if (useToggle) {
        return OnOffButton().apply {
          addActionListener(listener)
        }
      }
      return object : JCheckBox() {
        private var myBaseline = -1

        init {
          addActionListener(listener)
        }

        override fun getBaseline(width: Int, height: Int): Int {
          if (myBaseline == -1) {
            val checkBox = JCheckBox("Foo", true) // NON-NLS
            val size = checkBox.preferredSize
            myBaseline = checkBox.getBaseline(size.width, size.height) - JBUIScale.scale(1)
          }
          return myBaseline
        }

        override fun setUI(ui: ButtonUI) {
          myBaseline = -1
          super.setUI(ui)
        }

        override fun getPreferredSize(): Dimension {
          val size = super.getPreferredSize()
          return Dimension(size.width + JBUIScale.scale(8), size.height + JBUIScale.scale(2))
        }
      }
    }

    @JvmStatic
    fun createRatingLabel(panel: JPanel, text: @Nls String, icon: Icon?): JLabel {
      return createRatingLabel(panel, null, text, icon, null, true)
    }

    @JvmStatic
    fun createVersionLabel(panel: JPanel, text: @Nls String?, isBundledUpdate: Boolean): JLabel {
      val label = createRatingLabel(panel, null, null, null, null, true)
      setVersionLabelState(label, text, isBundledUpdate)
      return label
    }

    @JvmStatic
    fun setVersionLabelState(versionLabel: JLabel, text: @Nls String?, isBundledUpdate: Boolean) {
      if (isBundledUpdate) {
        if (versionLabel.toolTipText == null) {
          versionLabel.toolTipText = IdeBundle.message("plugin.status.is.updated.bundled.plugin.tooltip")
        }
        if (versionLabel.icon != AllIcons.Plugins.Updated) {
          versionLabel.icon = AllIcons.Plugins.Updated
        }
      }
      else {
        versionLabel.toolTipText = null
        versionLabel.icon = null
      }
      versionLabel.text = text
    }

    @JvmStatic
    fun createRatingLabel(panel: JPanel, constraints: Any?, text: @Nls String?, icon: Icon?, color: Color?, tiny: Boolean): JLabel {
      val label = JLabel(text, icon, SwingConstants.CENTER)
      label.isOpaque = false
      label.iconTextGap = 2
      if (color != null) {
        label.foreground = color
      }
      panel.add(if (tiny) PluginManagerConfigurable.setTinyFont(label) else label, constraints)
      return label
    }

    internal fun shouldHidePluginUpdateSourceUI(installationState: PluginInstallationState?): Boolean {
      return when {
        installationState == null -> true
        installationState.status == PluginStatus.UNINSTALLED_WITHOUT_RESTART -> true
        installationState.fullyInstalled -> false
        installationState.status == PluginStatus.INSTALLED_WITHOUT_RESTART -> false
        installationState.status == PluginStatus.INSTALLED_AND_REQUIRED_RESTART -> false
        else -> true
      }
    }
  }
}
