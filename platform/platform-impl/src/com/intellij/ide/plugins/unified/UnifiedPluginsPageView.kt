// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleId
import com.intellij.ide.plugins.UnifiedPluginBundleItem
import com.intellij.ide.plugins.UnifiedPluginsPageDensityVariant
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.newui.ListPluginComponent
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.setToolTipText
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ActionManagerEx
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.impl.ApplicationInfoImpl.DEFAULT_PLUGINS_HOST
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.Divider
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.shortenTextWithEllipsis
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBLayeredPane
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.SearchFieldWithExtension
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.ListLayout
import com.intellij.ui.border.CustomLineBorder
import com.intellij.ui.paint.useCopy
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.ui.DocumentAdapter
import com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.table.ComponentsListFocusTraversalPolicy
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.GridBagLayout
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.LayoutManager
import java.awt.LayoutManager2
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.event.KeyEvent
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.accessibility.AccessibleStateSet
import javax.swing.DefaultListModel
import javax.swing.AbstractAction
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent
import org.jetbrains.annotations.Nls

internal class UnifiedPluginsPageView @RequiresEdt constructor(
  private val onSearchChanged: (String) -> Unit,
  private val onSelectionChanged: (List<PluginOccurrenceId>) -> Unit,
  private val onSectionExpansionChanged: (PluginSectionId, Boolean) -> Unit,
  private val rowFactory: PluginRowFactory? = null,
  private val detailsPresenter: PluginDetailsPresenter? = null,
  private val onSectionRetryRequested: (PluginSectionId) -> Unit = {},
  onSearchControl: (UnifiedPluginSearchControlIntent) -> Unit = {},
  private val onBundledCategoryAction: (BundledPluginCategoryGroupState) -> Unit = {},
  private val createBundledCategoryPromotion: (String) -> JComponent? = { null },
  onBundleSelected: ((PluginBundleId?) -> Unit)? = null,
  onBundleAction: ((UnifiedPluginBundleItem) -> Unit)? = null,
  private val bundleActionState: (PluginBundleId) -> PluginBundleActionState = { PluginBundleActionState.READY },
  bundleDensity: UnifiedPluginsPageDensityVariant = UnifiedPluginsPageDensityVariant.Baseline,
  bundleMemberRowFactory: PluginRowFactory? = null,
) : AutoCloseable {
  private val searchField = SearchTextField(SEARCH_HISTORY_PROPERTY)
  private val searchToolbar = UnifiedPluginsSearchToolbar(onSearchControl)
  private val noResultsText = IdeBundle.message("plugins.configurable.nothing.found")
  private val sectionsPanel = JBPanelWithEmptyText(ListLayout.vertical(SECTION_GAP)).apply {
    emptyText.text = noResultsText
  }
  private val scrollPane = object : JBScrollPane(sectionsPanel) {
    override fun doLayout() {
      super.doLayout()
      val scrollBar = verticalScrollBar
      val topInset = JBUI.scale(SECTION_HEADER_HEIGHT).coerceAtMost(scrollBar.height)
      scrollBar.setBounds(scrollBar.x, scrollBar.y + topInset, scrollBar.width, scrollBar.height - topInset)
    }
  }
  private val stickyHeaderHost = StickyHeaderHost()
  private val operationProgressPluginIds = HashSet<PluginId>()
  val operationStatusComponent: JBLabel = object : JBLabel(AnimatedIcon.Default()) {
    override fun getPreferredSize(): Dimension =
      super.getPreferredSize().apply { width = width.coerceAtMost(JBUI.scale(OPERATION_STATUS_MAX_WIDTH)) }

    override fun getToolTipText(event: MouseEvent?): String? =
      text.takeIf { width < super.getPreferredSize().width }
  }.apply {
    isVisible = false
    foreground = UIUtil.getContextHelpForeground()
    iconTextGap = JBUI.scale(6)
  }
  private val scrollContainer = JBLayeredPane()
  private val sectionViews = LinkedHashMap<PluginSectionId, SectionView>()
  private val bundleSection = onBundleSelected?.let { select ->
    UnifiedPluginBundleSectionView(bundleDensity, { id ->
      val wasSelected = id == renderedState?.selectedBundle
      select(id)
      if (wasSelected) returnToBundle()
    }, ::onSectionRealizationChanged)
  }
  private val bundleDetails = bundleSection?.let {
    UnifiedPluginBundleDetailsView(bundleDensity, onBundleAction, bundleMemberRowFactory) { occurrenceId, row ->
      detailsPresenter?.beforeRowRelease(occurrenceId, row)
    }
  }
  private val bundleBackLink = bundleDetails?.let {
    ActionLink().apply {
      icon = AllIcons.Actions.Back
      isFocusable = true
      addActionListener { returnToBundle() }
    }
  }
  private val bundleMemberHeader = bundleBackLink?.let { link ->
    JPanel(HorizontalLayout(0)).apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      border = JBUI.Borders.empty(6, 16)
      isVisible = false
      add(link)
    }
  }
  private val detailsCards = bundleDetails?.let { JPanel(CardLayout()) }
  private val rowReconciler = rowFactory?.createReconciler { occurrenceId, row ->
    detailsPresenter?.beforeRowRelease(occurrenceId, row)
  }
  private var stickySectionView: SectionView? = null
  private var renderedState: UnifiedPluginsPageState? = null
  private var selectedBundleMember: PluginId? = null
  private var renderedSearchControls: UnifiedPluginsSearchControlsState? = null
  private var pendingSelectionRevealRevision: Long? = null
  private var pendingFooterFocus: (() -> Unit)? = null
  private var handlingViewportChange = false
  private var rendering = false
  private var updatingSearchField = false
  private val resultsAnnouncementTimer: Timer
  private var lastAnnouncedResults: ResultsAnnouncementSignature? = null

  val component: JComponent
  val preferredFocusedComponent: JComponent = searchField.textEditor
  val searchComponent: JComponent = SearchFieldWithExtension(
    searchToolbar.component,
    searchField,
    verticalContentInset = 0,
  ).apply {
    val maximumWidth = JBUI.scale(SEARCH_COMPONENT_WIDTH)
    preferredSize = Dimension(maximumWidth, preferredSize.height)
    maximumSize = Dimension(maximumWidth, maximumSize.height)
  }

  private var typingFocusManager: KeyboardFocusManager? = null
  private val typingForwarder = KeyEventDispatcher { event ->
    event.id == KeyEvent.KEY_TYPED && !event.isConsumed && forwardTypedCharacterToSearch(event)
  }

  init {
    require(detailsPresenter == null || rowFactory != null) { "Plugin details require real plugin rows" }
    configureSearchField()

    sectionsPanel.apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      border = JBUI.Borders.emptyBottom(SECTION_GAP)
    }

    scrollPane.apply {
      isFocusable = false
      border = JBUI.Borders.empty()
      setOverlappingScrollBar(true)
      horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
      verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
      horizontalScrollBar.isFocusable = false
      verticalScrollBar.isOpaque = false
      verticalScrollBar.isFocusable = false
      viewport.background = PluginManagerConfigurable.MAIN_BG_COLOR
    }
    scrollPane.viewport.addChangeListener { handleViewportChange() }

    stickyHeaderHost.apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      isVisible = false
    }

    scrollContainer.apply {
      layout = ScrollContainerLayout(scrollPane)
      add(scrollPane, JLayeredPane.DEFAULT_LAYER as Any)
      add(stickyHeaderHost, JLayeredPane.PALETTE_LAYER as Any)
    }

    val listPanel = JPanel(BorderLayout()).apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      border = CustomLineBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, JBUI.insetsTop(1))
      minimumSize = Dimension(JBUI.scale(PLUGIN_LIST_MIN_WIDTH), 0)
      add(scrollContainer, BorderLayout.CENTER)
      if (rowFactory != null) {
        isFocusTraversalPolicyProvider = true
        focusTraversalPolicy = object : ComponentsListFocusTraversalPolicy(true) {
          override fun getOrderedComponents(): List<Component> = focusTraversalOrder()
        }
      }
    }

    val pluginDetails = detailsPresenter?.component ?: createStaticDetailsComponent()
    val detailsComponent = detailsCards?.apply {
      add(JPanel(BorderLayout()).apply {
        add(checkNotNull(bundleMemberHeader), BorderLayout.NORTH)
        add(pluginDetails, BorderLayout.CENTER)
      }, "plugin")
      add(checkNotNull(bundleDetails).component, "bundle")
    } ?: pluginDetails
    val detailsMinimumSize = detailsComponent.minimumSize
    if (detailsMinimumSize.width < JBUI.scale(DETAILS_MIN_WIDTH)) {
      detailsComponent.minimumSize = Dimension(JBUI.scale(DETAILS_MIN_WIDTH), detailsMinimumSize.height)
    }

    component = object : OnePixelSplitter(false, SPLIT_STORAGE_DEFAULT_PROPORTION) {
      override fun addNotify() {
        super.addNotify()
        if (typingFocusManager == null) {
          typingFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager().also {
            it.addKeyEventDispatcher(typingForwarder)
          }
        }
      }

      override fun removeNotify() {
        removeTypingForwarder()
        super.removeNotify()
      }

      // JBSplitter saves each proportion change. Preserve this flag through nested layouts so only user changes reach storage.
      private var updatingDefaultProportion = false

      override fun createDivider(): Divider {
        return super.createDivider().apply {
          background = PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR
        }
      }

      override fun loadProportion() {
        if (PropertiesComponent.getInstance().isValueSet(SPLIT_PROPORTION_KEY)) {
          super.loadProportion()
        }
      }

      override fun saveProportion() {
        if (!updatingDefaultProportion) {
          super.saveProportion()
        }
      }

      override fun doLayout() {
        val availableWidth = width - insets.left - insets.right - dividerWidth
        if (availableWidth > 0 && !PropertiesComponent.getInstance().isValueSet(SPLIT_PROPORTION_KEY)) {
          val wasUpdatingDefaultProportion = updatingDefaultProportion
          updatingDefaultProportion = true
          try {
            proportion = defaultListProportion(availableWidth)
          }
          finally {
            updatingDefaultProportion = wasUpdatingDefaultProportion
          }
        }
        super.doLayout()
      }
    }.apply {
      accessibleContext.accessibleName = IdeBundle.message("title.plugins")
      lackOfSpaceStrategy = Splitter.LackOfSpaceStrategy.HONOR_THE_FIRST_MIN_SIZE
      firstComponent = listPanel
      secondComponent = detailsComponent
      setAndLoadSplitterProportionKey(SPLIT_PROPORTION_KEY)
    }
    resultsAnnouncementTimer = Timer(RESULTS_ANNOUNCEMENT_DELAY_MS) { announceRenderedResults() }.apply {
      isRepeats = false
    }
  }

  @RequiresEdt
  fun render(state: UnifiedPluginsPageState, showMarketplaceLink: Boolean = false, revealSelection: Boolean = false) {
    val viewportAnchor = captureViewportAnchor()
    val selectedOccurrence = state.selectedOccurrence?.takeIf { it == renderedState?.selectedOccurrence }
    val visibleSelectedRow = selectedOccurrence?.let { occurrenceId ->
      rowReconciler?.row(occurrenceId)?.takeIf {
        sectionViews[occurrenceId.sectionId]?.occurrenceBounds(occurrenceId, sectionsPanel)
          ?.intersects(scrollPane.viewport.viewRect) == true
      }
    }
    val previousQueryRevision = renderedState?.query?.revision
    if (previousQueryRevision != null && previousQueryRevision != state.query.revision) {
      pendingSelectionRevealRevision = state.query.revision
    }
    if (renderedState?.selectedBundle != state.selectedBundle) selectedBundleMember = null
    renderedState = state
    rendering = true
    try {
      updateSearchField(state.query.rawQuery)
      updateSearchControls(state.searchControls)
      sectionsPanel.accessibleContext.accessibleName = noResultsText.takeIf { state.sections.isEmpty() && state.bundles.isEmpty() }
      bundleSection?.render(state.bundles, state.selectedBundle, state.bundleMembers)

      val visibleSectionIds = state.sections.mapTo(HashSet(), PluginSectionState::id)
      val removedSectionIds = sectionViews.keys.filter { it !in visibleSectionIds }
      removedSectionIds.forEach { sectionId ->
        val removedSectionView = sectionViews.remove(sectionId) ?: return@forEach
        if (stickySectionView === removedSectionView) {
          setStickySection(null)
        }
        sectionsPanel.remove(removedSectionView.component)
      }

      val orderedSectionViews = ArrayList<SectionView>(state.sections.size)
      for (section in state.sections) {
        val sectionView = sectionViews.getOrPut(section.id) {
          SectionView(
            section.id,
            isRendering = { rendering },
            onSelectionChanged = onSelectionChanged,
            onExpansionChanged = onSectionExpansionChanged,
            onRetryRequested = onSectionRetryRequested,
            onRealizationChanged = ::onSectionRealizationChanged,
            onBundledCategoryAction = onBundledCategoryAction,
            createBundledCategoryPromotion = createBundledCategoryPromotion,
            realRows = rowFactory != null,
            onRestoreFooterFocus = { previewRow, header ->
              pendingFooterFocus = {
                val row = previewRow?.let { rowReconciler?.row(it) }
                focusKeyboardControl(row?.component ?: header)
              }
            },
          )
        }
        sectionView.render(section, state.query.revision, state.selectedOccurrences, viewportAnchor?.id, showMarketplaceLink)
        orderedSectionViews.add(sectionView)
      }
      reconcileSectionOrder(orderedSectionViews, state)
      renderBundleOverview(state)
      reconcileRealRows(state)
    }
    finally {
      rendering = false
    }

    layoutRenderedSections()
    restoreViewportAnchor(viewportAnchor)
    updateStickyHeader()
    if (revealSelection || visibleSelectedRow != null && rowReconciler?.row(selectedOccurrence) !== visibleSelectedRow) {
      pendingSelectionRevealRevision = state.query.revision
    }
    revealPendingSelection()
    val restoreFooterFocus = pendingFooterFocus
    pendingFooterFocus = null
    restoreFooterFocus?.invoke()
    sectionsPanel.repaint()
    scheduleResultsAnnouncement()
  }

  @RequiresEdt
  fun renderOperationStatus(
    items: List<PluginItemState>,
    uninstallingPlugins: List<PluginUiModel>,
    updateAllProgress: UnifiedPluginUpdateAllPresentation.Running?,
    showUpdateCheck: Boolean,
  ) {
    val activeItems = items.filter { it.rowInput?.operationInProgress == true }
    if (activeItems.isEmpty()) operationProgressPluginIds.clear()
    else activeItems.mapTo(operationProgressPluginIds, PluginItemState::pluginId)

    if (uninstallingPlugins.isNotEmpty()) {
      val plugin = uninstallingPlugins.singleOrNull()
      val status = if (plugin == null) IdeBundle.message("plugins.configurable.operation.uninstalling.plugins", uninstallingPlugins.size)
                   else IdeBundle.message("plugins.configurable.operation.uninstalling.plugin", plugin.name ?: plugin.pluginId.idString)
      setOperationStatus(status)
      return
    }
    if (updateAllProgress != null) {
      setOperationStatus(IdeBundle.message("plugins.configurable.operation.updating.plugins", updateAllProgress.prepared, updateAllProgress.total))
      return
    }
    if (activeItems.isEmpty()) {
      setOperationStatus(if (showUpdateCheck) IdeBundle.message("plugins.configurable.operation.checking.updates") else null)
      return
    }

    val allUpdates = activeItems.all { it.rowInput?.installedPlugin != null || it.rowInput?.updateDescriptor != null }
    val total = operationProgressPluginIds.size
    val status = when {
      allUpdates && total > 1 -> IdeBundle.message("plugins.configurable.operation.updating.plugins", total - activeItems.size, total)
      activeItems.size == 1 -> IdeBundle.message(
        if (allUpdates) "plugins.configurable.operation.updating.plugin" else "plugins.configurable.operation.installing.plugin",
        activeItems.single().let { it.name ?: it.pluginId.idString },
      )
      else -> IdeBundle.message("plugins.configurable.operation.installing.plugins", activeItems.size)
    }
    setOperationStatus(status)
  }

  private fun setOperationStatus(status: @Nls String?) {
    operationStatusComponent.apply {
      text = status
      toolTipText = status
      accessibleContext.accessibleName = status
      isVisible = status != null
    }
  }

  @RequiresEdt
  fun requestSearchFocus() {
    IdeFocusManager.getGlobalInstance().requestFocus(searchField, true)
  }

  @RequiresEdt
  fun setSearchQuery(query: String) {
    updateSearchField(query)
  }

  private fun updateSearchField(query: String) {
    if (searchField.text == query) return
    updatingSearchField = true
    try {
      searchField.text = query
    }
    finally {
      updatingSearchField = false
    }
  }

  private fun updateSearchControls(state: UnifiedPluginsSearchControlsState) {
    if (renderedSearchControls == state) return
    renderedSearchControls = state
    searchToolbar.render(state)
  }

  @RequiresEdt
  override fun close() {
    removeTypingForwarder()
    resultsAnnouncementTimer.stop()
    setStickySection(null)
    detailsPresenter?.close()
    bundleDetails?.close()
    rowReconciler?.close()
    rowFactory?.rowsRendered(emptyList())
    sectionViews.values.forEach { it.setRealRows(emptyList()) }
    renderedState = null
    selectedBundleMember = null
    pendingSelectionRevealRevision = null
  }

  private fun removeTypingForwarder() {
    typingFocusManager?.removeKeyEventDispatcher(typingForwarder)
    typingFocusManager = null
  }

  private fun reconcileRealRows(state: UnifiedPluginsPageState) {
    val factory = rowFactory
    if (factory != null) {
      val reconciler = checkNotNull(rowReconciler)
      val specifications = state.sections.flatMap { section ->
        sectionViews[section.id].orEmptyRealizedItems().map { item -> factory.specification(section, item) }
      }
      val bindings = reconciler.reconcile(specifications)
      val bindingsBySection = bindings.groupBy { it.occurrenceId.sectionId }
      sectionViews.values.forEach { sectionView ->
        sectionView.setRealRows(bindingsBySection[sectionView.id].orEmpty())
      }
      factory.rowsRendered(bindings, keyboardNavigationOrder(state))
      val selectedOccurrences = state.selectedOccurrences.toHashSet()
      bindings.forEach { binding -> binding.row.renderSelection(binding.occurrenceId in selectedOccurrences) }
    }
    renderDetails(state)
  }

  private fun keyboardNavigationOrder(state: UnifiedPluginsPageState): List<JComponent> =
    sectionComponents(state, { it.keyboardNavigationComponents() }, { it.keyboardRows() })

  private fun renderBundleOverview(state: UnifiedPluginsPageState) {
    val overview = bundleDetails ?: return
    val bundle = state.bundles.firstOrNull { it.id == state.selectedBundle }
    if (bundle == null) overview.close()
    else overview.render(bundle, state.bundleMembers, bundleActionState(bundle.id))
  }

  @RequiresEdt
  fun openBundleMemberDetails(occurrenceId: PluginOccurrenceId, fromMouse: Boolean) {
    val state = renderedState ?: return
    if (detailsPresenter == null || bundleDetails?.memberSelection(occurrenceId.pluginId)?.occurrenceId != occurrenceId) return
    selectedBundleMember = occurrenceId.pluginId
    renderDetails(state)
    val focusTarget = if (fromMouse) bundleSection?.focusRow(state.selectedBundle) else bundleBackLink
    focusTarget?.let { IdeFocusManager.getGlobalInstance().requestFocus(it, true) }
  }

  private fun returnToBundle() {
    val state = renderedState ?: return
    val id = selectedBundleMember ?: return
    selectedBundleMember = null
    renderDetails(state)
    val memberRow = bundleDetails?.memberSelection(id)?.row?.component ?: return
    IdeFocusManager.getGlobalInstance().requestFocus(memberRow, true)
  }

  private fun renderDetails(state: UnifiedPluginsPageState) {
    val bundle = state.selectedBundle?.let { id -> state.bundles.firstOrNull { it.id == id } }
    val member = selectedBundleMember?.let { bundleDetails?.memberSelection(it) }
    if (member == null) selectedBundleMember = null
    bundleMemberHeader?.isVisible = member != null
    if (bundle != null && member != null) {
      bundleBackLink?.text = IdeBundle.message("plugin.bundles.details.back", bundle.name)
    }
    detailsCards?.let { cards ->
      (cards.layout as CardLayout).show(cards, if (bundle != null && member == null) "bundle" else "plugin")
    }

    val presenter = detailsPresenter ?: return
    if (member != null) {
      presenter.render(pluginDetailsMode(member.occurrenceId.sectionId), listOf(member))
      return
    }
    val occurrenceId = state.selectedOccurrence
    val mode = occurrenceId?.let { pluginDetailsMode(it.sectionId) }
               ?: if (state.query.usesMarketplaceSearch()) PluginDetailsMode.MARKETPLACE else PluginDetailsMode.LOCAL
    val selection = state.selectedOccurrences.mapNotNull { selectedOccurrence ->
      rowReconciler?.row(selectedOccurrence)?.let { PluginDetailsSelection(selectedOccurrence, it) }
    }
    presenter.render(mode, selection)
  }

  internal fun focusTraversalOrder(): List<Component> {
    val state = renderedState ?: return emptyList()
    val sections = state.sections.mapNotNull { sectionViews[it.id] }
    val selectedRow = state.selectedOccurrence?.let { rowReconciler?.row(it) }
    val activeRow = selectedRow ?: sections.firstNotNullOfOrNull { section ->
      section.firstRealRowOccurrence()?.let { rowReconciler?.row(it) }
    }
    return sectionComponents(state, { it.focusTraversalComponents(activeRow) }, { listOfNotNull(it.focusRow(state.selectedBundle)) })
  }

  private fun <T> sectionComponents(
    state: UnifiedPluginsPageState,
    pluginComponents: (SectionView) -> List<T>,
    bundleComponents: (UnifiedPluginBundleSectionView) -> List<T>,
  ): List<T> = buildList {
    val bundleIndex = bundleSectionIndex(state)
    state.sections.forEachIndexed { index, section ->
      if (index == bundleIndex) bundleSection?.let { addAll(bundleComponents(it)) }
      sectionViews[section.id]?.let { addAll(pluginComponents(it)) }
    }
    if (bundleIndex == state.sections.size) bundleSection?.let { addAll(bundleComponents(it)) }
  }

  private fun bundleSectionIndex(state: UnifiedPluginsPageState): Int {
    if (bundleSection == null || state.bundles.isEmpty()) return -1
    return state.sections.indexOfFirst { section ->
      section.id != PluginSectionId.Installing && section.id != PluginSectionId.Installed && section.id != PluginSectionId.Bundled
    }.takeIf { it >= 0 } ?: state.sections.size
  }

  private fun createStaticDetailsComponent(): JComponent {
    val emptyDetailsLabel = JBLabel(IdeBundle.message("plugins.configurable.details.none.selected")).apply {
      foreground = UIUtil.getContextHelpForeground()
    }
    return JPanel(GridBagLayout()).apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      accessibleContext.accessibleName = emptyDetailsLabel.text
      add(emptyDetailsLabel)
    }
  }

  private fun reconcileSectionOrder(orderedSectionViews: List<SectionView>, state: UnifiedPluginsPageState) {
    val order = orderedSectionViews.mapTo(ArrayList()) { it.component }
    val bundleIndex = bundleSectionIndex(state)
    bundleSection?.component?.let { component ->
      if (bundleIndex < 0) sectionsPanel.remove(component)
      else order.add(bundleIndex, component)
    }
    bundleSection?.setDividerVisible(bundleIndex > 0)
    order.forEachIndexed { index, sectionComponent ->
      if (sectionComponent.parent !== sectionsPanel) {
        sectionsPanel.add(sectionComponent, index)
      }
      else if (sectionsPanel.getComponent(index) !== sectionComponent) {
        sectionsPanel.setComponentZOrder(sectionComponent, index)
      }
    }
    orderedSectionViews.forEachIndexed { index, sectionView ->
      sectionView.setDividerVisible(index > 0 || bundleIndex == 0)
    }
  }

  private fun captureViewportAnchor(): ViewportAnchor? {
    val viewRect = scrollPane.viewport.viewRect
    if (viewRect.isEmpty) return null

    val occurrence = sectionViews.values
                       .asSequence()
                       .sortedBy { it.component.y }
                       .firstNotNullOfOrNull { it.firstVisibleOccurrence(sectionsPanel, viewRect) }
                     ?: return null
    return ViewportAnchor(occurrence.id, occurrence.bounds.y - viewRect.y)
  }

  private fun layoutRenderedSections() {
    sectionsPanel.revalidate()
    scrollContainer.doLayout()
    scrollPane.doLayout()
    scrollPane.viewport.doLayout()
    sectionsPanel.doLayout()
    sectionViews.values.forEach(SectionView::doLayout)
    stickyHeaderHost.doLayout()
  }

  private fun restoreViewportAnchor(anchor: ViewportAnchor?) {
    if (anchor == null) return
    val bounds = sectionViews[anchor.id.sectionId]?.occurrenceBounds(anchor.id, sectionsPanel) ?: return

    val viewport = scrollPane.viewport
    val maximumY = (sectionsPanel.height - viewport.extentSize.height).coerceAtLeast(0)
    val targetY = (bounds.y - anchor.offsetFromViewport).coerceIn(0, maximumY)
    viewport.viewPosition = Point(viewport.viewPosition.x, targetY)
  }

  private fun handleViewportChange() {
    if (rendering || handlingViewportChange) return

    handlingViewportChange = true
    try {
      val viewRect = scrollPane.viewport.viewRect
      if (sectionViews.values.count { it.realizeVisibleItems(sectionsPanel, viewRect) } > 0) {
        renderedState?.let(::reconcileRealRows)
        layoutRenderedSections()
      }
      updateStickyHeader()
      revealPendingSelection()
    }
    finally {
      handlingViewportChange = false
    }
  }

  private fun onSectionRealizationChanged() {
    renderedState?.let(::reconcileRealRows)
    layoutRenderedSections()
    updateStickyHeader()
    revealPendingSelection()
  }

  private fun revealPendingSelection() {
    val state = renderedState ?: return
    if (pendingSelectionRevealRevision != state.query.revision) return
    val occurrenceId = state.selectedOccurrence ?: return
    if (!revealOccurrence(occurrenceId)) return

    pendingSelectionRevealRevision = null
    updateStickyHeader()
  }

  @RequiresEdt
  fun revealKeyboardSelection(occurrenceId: PluginOccurrenceId) {
    if (revealOccurrence(occurrenceId)) updateStickyHeader()
  }

  @RequiresEdt
  fun focusKeyboardControl(control: JComponent) {
    if (!control.isFocusable || !control.isEnabled) return
    if (SwingUtilities.isDescendingFrom(control, sectionsPanel)) {
      val bounds = SwingUtilities.convertRectangle(control, Rectangle(control.size), sectionsPanel)
      if (revealBounds(bounds)) updateStickyHeader()
    }
    else if (!SwingUtilities.isDescendingFrom(control, stickyHeaderHost)) return
    control.requestFocus(FocusEvent.Cause.TRAVERSAL)
  }

  private fun revealOccurrence(occurrenceId: PluginOccurrenceId): Boolean {
    val bounds = sectionViews[occurrenceId.sectionId]?.occurrenceBounds(occurrenceId, sectionsPanel) ?: return false
    return revealBounds(bounds)
  }

  private fun revealBounds(bounds: Rectangle): Boolean {
    val viewport = scrollPane.viewport
    val viewRect = viewport.viewRect
    if (viewRect.isEmpty) return false

    val stickyHeaderHeight = stickySectionView?.headerPreferredHeight?.takeIf { stickyHeaderHost.isVisible } ?: 0
    val visibleTop = viewRect.y + stickyHeaderHeight
    val visibleBottom = viewRect.y + viewRect.height
    val availableHeight = (viewRect.height - stickyHeaderHeight).coerceAtLeast(0)
    val targetY = when {
      bounds.y < visibleTop -> bounds.y - stickyHeaderHeight
      bounds.height > availableHeight -> bounds.y - stickyHeaderHeight
      bounds.y + bounds.height > visibleBottom -> bounds.y + bounds.height - viewRect.height
      else -> return true
    }
    val maximumY = (sectionsPanel.height - viewport.extentSize.height).coerceAtLeast(0)
    viewport.viewPosition = Point(viewport.viewPosition.x, targetY.coerceIn(0, maximumY))
    return true
  }

  private fun updateStickyHeader() {
    val viewRect = scrollPane.viewport.viewRect
    if (viewRect.isEmpty || sectionsPanel.width == 0) {
      setStickySection(null)
      return
    }

    val bundle = bundleSection?.component?.takeIf { it.parent === sectionsPanel }
    if (bundle != null && viewRect.y in bundle.y until bundle.y + bundle.height) {
      setStickySection(null)
      return
    }

    val orderedSections = sectionViews.values.sortedBy { it.component.y }
    val stickyIndex = orderedSections.indexOfLast { sectionView ->
      sectionView.headerBounds(sectionsPanel).y <= viewRect.y
    }
    if (stickyIndex < 0) {
      setStickySection(null)
      return
    }

    val stickySection = orderedSections[stickyIndex]
    setStickySection(stickySection)

    val headerBounds = stickySection.headerBounds(sectionsPanel)
    val viewportOrigin = SwingUtilities.convertPoint(scrollPane.viewport, Point(), scrollContainer)
    val headerHeight = stickySection.headerPreferredHeight
    val nextHeaderTop = orderedSections.getOrNull(stickyIndex + 1)
      ?.headerBounds(sectionsPanel)
      ?.let { it.y - viewRect.y + viewportOrigin.y }
    val stickyY = if (nextHeaderTop == null) {
      viewportOrigin.y
    }
    else {
      minOf(viewportOrigin.y, nextHeaderTop - headerHeight)
    }
    stickyHeaderHost.showDivider = stickyY < viewportOrigin.y
    stickyHeaderHost.showGradient = stickyY == viewportOrigin.y &&
                                        stickySection.hasItemsBehindHeader(sectionsPanel, viewRect.y, headerHeight)
    val stickyX = headerBounds.x - viewRect.x + viewportOrigin.x
    val stickyWidth = viewRect.width
    stickyHeaderHost.updateOverflow(headerHeight)
    val stickyBounds = Rectangle(
      stickyX,
      stickyY,
      stickyWidth,
      headerHeight + JBUI.scale(STICKY_HEADER_GRADIENT_HEIGHT),
    )
    stickyHeaderHost.bounds = stickyBounds
    stickyHeaderHost.doLayout()
    stickySection.doLayout()
    stickyHeaderHost.repaint()
  }

  private fun setStickySection(sectionView: SectionView?) {
    if (stickySectionView === sectionView) return

    stickySectionView?.moveHeaderBack(stickyHeaderHost)
    stickySectionView = sectionView
    if (sectionView == null) {
      stickyHeaderHost.showDivider = false
      stickyHeaderHost.showGradient = false
      stickyHeaderHost.isVisible = false
      stickyHeaderHost.removeAll()
    }
    else {
      sectionView.moveHeaderTo(stickyHeaderHost)
      stickyHeaderHost.isVisible = true
    }
  }

  private fun scheduleResultsAnnouncement() {
    if (AccessibleAnnouncerUtil.isAnnouncingAvailable()) {
      resultsAnnouncementTimer.restart()
    }
  }

  private fun announceRenderedResults() {
    val state = renderedState ?: return
    if (!component.isShowing) return
    val signature = resultsAnnouncementSignature(state)
    if (signature == lastAnnouncedResults) return
    lastAnnouncedResults = signature
    AccessibleAnnouncerUtil.announce(component as Accessible, pluginResultsAnnouncement(state), false)
  }

  private fun resultsAnnouncementSignature(state: UnifiedPluginsPageState): ResultsAnnouncementSignature {
    return ResultsAnnouncementSignature(
      queryRevision = state.query.revision,
      sections = state.sections.map { section ->
        SectionAnnouncementSignature(section.id, section.count, section.status)
      },
      bundleCount = state.bundles.size,
    )
  }

  private fun forwardTypedCharacterToSearch(event: KeyEvent): Boolean {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return false
    if (owner is JTextComponent || !component.isShowing) return false
    if (!SwingUtilities.isDescendingFrom(owner, scrollPane) && !SwingUtilities.isDescendingFrom(owner, stickyHeaderHost)) return false
    if (event.isControlDown || event.isMetaDown) return false
    val typed = event.keyChar
    if (typed == KeyEvent.CHAR_UNDEFINED || typed <= ' ' || Character.isISOControl(typed)) return false

    val editor = searchField.textEditor
    editor.requestFocusInWindow()
    editor.caretPosition = editor.document.length
    editor.replaceSelection(typed.toString())
    event.consume()
    return true
  }

  private fun configureSearchField() {
    searchField.textEditor.apply {
      addKeyListener(object : KeyAdapter() {
        override fun keyPressed(event: KeyEvent) {
          if (event.isConsumed || event.keyCode != KeyEvent.VK_DOWN || event.modifiersEx != 0) return
          if (focusListFromSearch()) event.consume()
        }
      })
      accessibleContext.accessibleName = IdeBundle.message("plugin.manager.search.accessible.name")
      emptyText.text = IdeBundle.message("plugin.manager.search.all.plugins")
      background = PluginManagerConfigurable.SEARCH_BG_COLOR
      // A text field without an action listener forwards Enter to the dialog's default button.
      addActionListener { }
      document.addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) {
          if (!updatingSearchField) {
            onSearchChanged(searchField.text)
          }
        }
      })
    }
  }

  private fun focusListFromSearch(): Boolean {
    if (rowFactory == null) return false
    val state = renderedState ?: return false
    if (state.selectedBundle != null) {
      bundleSection?.focusRow(state.selectedBundle)?.let {
        focusKeyboardControl(it)
        return true
      }
    }
    val selectedRow = state.selectedOccurrence?.let { rowReconciler?.row(it) }
    if (selectedRow != null) {
      focusKeyboardControl(selectedRow.component)
      return true
    }
    val first = keyboardNavigationOrder(state).firstOrNull() ?: return false
    val occurrenceId = sectionViews.values.firstNotNullOfOrNull { it.occurrenceOf(first) }
    val row = occurrenceId?.let { rowReconciler?.row(it) }
    if (row != null) row.selectAndFocusFromKeyboard() else focusKeyboardControl(first)
    return true
  }

  private class SectionView(
    val id: PluginSectionId,
    private val isRendering: () -> Boolean,
    private val onSelectionChanged: (List<PluginOccurrenceId>) -> Unit,
    onExpansionChanged: (PluginSectionId, Boolean) -> Unit,
    onRetryRequested: (PluginSectionId) -> Unit,
    private val onRealizationChanged: () -> Unit,
    private val onBundledCategoryAction: (BundledPluginCategoryGroupState) -> Unit,
    private val createBundledCategoryPromotion: (String) -> JComponent?,
    private val realRows: Boolean,
    private val onRestoreFooterFocus: (PluginOccurrenceId?, JComponent) -> Unit,
  ) {
    private val model = DefaultListModel<PluginItemState>()
    private val titleLabel = JBLabel()
    private val statusLabel = JBLabel()
    private val titleAndStatus = JPanel().apply {
      val horizontalLayout = HorizontalLayout(SECTION_HEADER_TEXT_GAP)
      layout = object : LayoutManager2 by horizontalLayout {
        override fun layoutContainer(parent: Container) {
          updateTitlePresentation(parent.width)
          horizontalLayout.layoutContainer(parent)
        }
      }
      isOpaque = false
      add(titleLabel)
      add(statusLabel)
    }
    private val loadingIcon = AnimatedIcon.Default()
    private val errorLabel = JBLabel()
    private val retryLink = ActionLink().apply {
      text = IdeBundle.message("plugin.manager.refresh")
      addActionListener { onRetryRequested(id) }
    }
    private val errorPanel = JPanel(HorizontalLayout(JBUI.scale(ERROR_RETRY_GAP))).apply {
      isOpaque = false
      isVisible = false
      border = JBUI.Borders.empty(ERROR_INSET, ERROR_LEFT_INSET, ERROR_INSET, ERROR_INSET)
      add(errorLabel)
    }
    private val list = JBList(model)
    private val rowsPanel = JPanel(ListLayout.vertical(ROW_GAP)).apply {
      background = PluginManagerConfigurable.MAIN_BG_COLOR
      isFocusable = false
    }
    private val realRowComponents = LinkedHashMap<PluginOccurrenceId, JComponent>()
    private val categoryHeaderViews = LinkedHashMap<String, CategoryHeaderView>()
    private val categoryPromotionPanels = LinkedHashMap<String, JComponent>()
    private val categoriesWithoutPromotion = HashSet<String>()
    private val unrealizedItemsSpacer = JPanel().apply {
      isFocusable = false
      isOpaque = false
    }
    private val marketplaceLink = if (id == PluginSectionId.Suggested) createMarketplaceLink() else null
    private val marketplaceLinkPanel = marketplaceLink?.let { link ->
      SelectablePanel().apply {
        configureSectionButton(this, link, isFooter = true)
        isVisible = false
      }
    }
    private val headerSlot = JPanel(BorderLayout()).apply {
      isOpaque = false
    }
    private val header: JComponent
    private val fullHeaderButton: SectionHeaderButton
    private var items: List<PluginItemState> = emptyList()
    private var categoryGroups: List<BundledPluginCategoryGroupState> = emptyList()
    private var categoryGroupsByPluginId: Map<PluginId, BundledPluginCategoryGroupState> = emptyMap()
    private var categoryStartIndices: IntArray = IntArray(0)
    private var realizedItemCount = 0
    private var renderedQueryRevision: Long? = null
    private var expanded = false
    private var fullTitle: @Nls String = ""
    private val expansionTextLabel = JBLabel().apply {
      foreground = UIUtil.getContextHelpForeground()
    }
    private val expansionChevronLabel = JBLabel().apply {
      horizontalAlignment = SwingConstants.CENTER
      verticalAlignment = SwingConstants.CENTER
    }
    private val expansionControl = JPanel(HorizontalLayout(EXPANSION_CONTROL_GAP)).apply {
      isOpaque = false
      border = JBUI.Borders.emptyLeft(SECTION_HEADER_TEXT_GAP)
      add(expansionTextLabel)
      add(expansionChevronLabel)
    }
    private val dividerBorder = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)
    private val expansionRowLabel = JBLabel().apply {
      foreground = UIUtil.getContextHelpForeground()
      horizontalAlignment = SwingConstants.LEADING
      horizontalTextPosition = SwingConstants.LEADING
      iconTextGap = JBUI.scale(EXPANSION_CONTROL_GAP)
    }
    private val expansionRow = SectionHeaderButton(isFooter = true) { onExpansionChanged(id, !expanded) }.apply {
      isVisible = false
      addContent(expansionRowLabel, BorderLayout.CENTER)
      forwardMouseEventsFromChildren()
    }
    private val footerActions = JPanel(ListLayout.vertical(ROW_GAP)).apply {
      isOpaque = false
      isVisible = false
      border = JBUI.Borders.emptyTop(ROW_GAP)
      add(expansionRow)
      marketplaceLinkPanel?.let { add(it) }
    }

    val component: JComponent

    init {
      titleLabel.font = titleLabel.font.deriveFont(Font.BOLD)
      statusLabel.foreground = UIUtil.getContextHelpForeground()

      list.apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        fixedCellHeight = JBUI.scale(STATIC_ROW_HEIGHT)
        background = PluginManagerConfigurable.MAIN_BG_COLOR
        cellRenderer = textListCellRenderer { item ->
          item.name ?: item.pluginId.idString
        }
        addListSelectionListener { event ->
          if (!event.valueIsAdjusting && !isRendering()) {
            if (selectedIndex == realizedItemCount - 1 && realizeNextChunk()) {
              onRealizationChanged()
            }
            onSelectionChanged(selectedValue?.let { listOf(PluginOccurrenceId(id, it.pluginId)) }.orEmpty())
          }
        }
      }
      titleLabel.labelFor = list
      if (realRows) {
        titleLabel.labelFor = rowsPanel
      }

      fullHeaderButton = SectionHeaderButton(
        onExpansionVisibilityChanged = { expansionControl.isVisible = it },
      ) { onExpansionChanged(id, !expanded) }.apply {
        addContent(titleAndStatus, BorderLayout.CENTER)
        addContent(expansionControl, BorderLayout.EAST)
        forwardMouseEventsFromChildren()
      }
      header = fullHeaderButton
      headerSlot.add(header)

      component = SectionPanel().apply {
        background = PluginManagerConfigurable.MAIN_BG_COLOR
        add(JPanel(BorderLayout()).apply {
          isOpaque = false
          add(headerSlot, BorderLayout.NORTH)
          add(errorPanel, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        add(if (realRows) rowsPanel else list, BorderLayout.CENTER)
        add(JPanel(BorderLayout()).apply {
          isOpaque = false
          add(unrealizedItemsSpacer, BorderLayout.NORTH)
          add(footerActions, BorderLayout.CENTER)
        }, BorderLayout.SOUTH)
      }
    }

    fun render(
      section: PluginSectionState,
      queryRevision: Long,
      selectedOccurrences: List<PluginOccurrenceId>,
      viewportAnchorOccurrence: PluginOccurrenceId?,
      showMarketplaceLink: Boolean,
    ) {
      check(section.id == id)
      val visibleItems = section.visibleItems
      marketplaceLinkPanel?.isVisible = showMarketplaceLink && visibleItems.size == section.items.size && when (section.status) {
        PluginSectionStatus.Ready -> true
        is PluginSectionStatus.Loading, is PluginSectionStatus.Degraded, is PluginSectionStatus.Failed -> false
      }

      val title = pluginSectionTitle(section)
      fullTitle = title
      titleLabel.text = title
      titleLabel.accessibleContext.accessibleName = title
      list.accessibleContext.accessibleName = title
      rowsPanel.accessibleContext.accessibleName = title

      val count = section.count
      statusLabel.apply {
        @NlsSafe val countText = when {
          count == null -> ""
          section.exceedsDisplayLimit -> IdeBundle.message(
            "plugins.configurable.count.more",
            PluginSectionState.MAX_DISPLAYED_ITEM_COUNT,
          )
          else -> count.toString()
        }
        text = countText
        icon = if (count == null) loadingIcon else null
        accessibleContext.accessibleName = if (count == null) {
          IdeBundle.message("plugins.configurable.section.loading", title)
        }
        else {
          text
        }
      }
      val error = when (val status = section.status) {
        is PluginSectionStatus.Degraded -> status.error
        is PluginSectionStatus.Failed -> status.error
        is PluginSectionStatus.Loading, PluginSectionStatus.Ready -> null
      }
      errorPanel.isVisible = error != null
      errorLabel.text = error?.message
      if (error?.retryable == true) {
        if (retryLink.parent !== errorPanel) errorPanel.add(retryLink)
      }
      else {
        errorPanel.remove(retryLink)
      }

      val preserveRealization = expanded &&
                                  section.expanded &&
                                  renderedQueryRevision == queryRevision &&
                                  hasSameRealizedPrefix(visibleItems)
      if (expanded != section.expanded && expansionRow.isVisible &&
          expansionRow.focusComponent.isFocusOwner && expansionRow.hasKeyboardFocus) {
        val previewTail = realRowComponents.keys.lastOrNull().takeIf { section.expanded }
        onRestoreFooterFocus(previewTail, fullHeaderButton.focusComponent)
      }
      expanded = section.expanded
      renderedQueryRevision = queryRevision
      val expansionText = IdeBundle.message(
        if (section.expanded) "plugins.configurable.show.less" else "plugins.configurable.show.more",
      )
      val expansionIcon = if (section.expanded) AllIcons.General.ChevronUp else AllIcons.General.ChevronDown
      val headerAccessibleName = listOfNotNull(
        statusLabel.text.takeIf { it.isNotEmpty() },
        expansionText.takeIf { section.canExpand },
      ).fold(title) { name, part -> IdeBundle.message("plugins.configurable.section.header.accessible.name", name, part) }
      fullHeaderButton.setPresentation(section.canExpand, section.expanded, headerAccessibleName)
      expansionTextLabel.text = expansionText
      expansionChevronLabel.icon = expansionIcon
      val showExpansionRow = section.canExpand && (!section.expanded || id != PluginSectionId.Suggested)
      expansionRow.isVisible = showExpansionRow
      footerActions.isVisible = showExpansionRow || marketplaceLinkPanel?.isVisible == true
      if (showExpansionRow) {
        val rowText = if (!section.expanded && count != null && !section.exceedsDisplayLimit) {
          IdeBundle.message("plugins.configurable.show.hidden.row", count - visibleItems.size)
        }
        else {
          expansionText
        }
        expansionRowLabel.text = rowText
        expansionRowLabel.icon = expansionIcon
        expansionRow.setPresentation(enabled = true, selected = section.expanded, accessibleName = rowText)
      }

      items = visibleItems
      categoryGroups = section.categoryGroups
      updateCategoryIndexes()
      val baseRealizedItemCount = if (section.expanded) {
        if (preserveRealization) realizedItemCount.coerceAtLeast(REALIZATION_CHUNK_SIZE) else REALIZATION_CHUNK_SIZE
      }
      else {
        items.size
      }
      val selectedItemCount = selectedOccurrences.asSequence()
                                .filter { it.sectionId == id }
                                .maxOfOrNull { occurrence -> items.indexOfFirst { it.pluginId == occurrence.pluginId } + 1 }
                              ?: 0
      val navigationItemCount = if (selectedItemCount in 1 until items.size) selectedItemCount + 1 else selectedItemCount
      val anchorItemCount = viewportAnchorOccurrence
                              ?.takeIf { it.sectionId == id }
                              ?.let { occurrence -> items.indexOfFirst { it.pluginId == occurrence.pluginId } + 1 }
                            ?: 0
      val requiredItemCount = maxOf(navigationItemCount, anchorItemCount)
      val targetRealizedItemCount = if (section.expanded) {
        roundUpToChunk(maxOf(baseRealizedItemCount, requiredItemCount))
      }
      else {
        baseRealizedItemCount
      }
      replaceRealizedItems(targetRealizedItemCount.coerceAtMost(items.size))
      list.isFocusable = !realRows && items.isNotEmpty()

      val selectedPluginId = selectedOccurrences.lastOrNull { it.sectionId == id }?.pluginId
      if (!realRows) {
        list.selectedIndex = model.indexOfPlugin(selectedPluginId)
      }

      if (header.parent !== headerSlot) {
        headerSlot.preferredSize = header.preferredSize
      }
    }

    private fun hasSameRealizedPrefix(updatedItems: List<PluginItemState>): Boolean {
      if (realizedItemCount > updatedItems.size) return false
      for (index in 0 until realizedItemCount) {
        if (items[index].pluginId != updatedItems[index].pluginId) return false
      }
      return true
    }

    private fun createMarketplaceLink(): ActionLink {
      return object : ActionLink() {
        override fun getUIClassID(): String = "ButtonUI"
      }.apply {
        text = IdeBundle.message("plugins.configurable.more.on.marketplace")
        setExternalLinkIcon()
        horizontalAlignment = SwingConstants.LEADING
        font = titleLabel.font
        foreground = UIUtil.getContextHelpForeground()
        isDefaultCapable = false
        addActionListener { BrowserUtil.browse(DEFAULT_PLUGINS_HOST) }
        addFocusListener(object : FocusAdapter() {
          override fun focusGained(event: FocusEvent) {
            val headerHeight = JBUI.scale(SECTION_HEADER_HEIGHT)
            scrollRectToVisible(Rectangle(0, -headerHeight, width, height + headerHeight))
          }
        })
        ActionManagerEx.withLazyActionManager(scope = null) { manager ->
          val actions = DefaultActionGroup(
            DumbAwareAction.create(IdeBundle.message("action.text.open.link.in.browser"), AllIcons.Nodes.PpWeb) { doClick() },
            DumbAwareAction.create(IdeBundle.message("action.text.copy.link.address"), AllIcons.Actions.Copy) {
              CopyPasteManager.getInstance().setContents(StringSelection(DEFAULT_PLUGINS_HOST))
            },
          )
          componentPopupMenu = manager.createActionPopupMenu("popup@browser.link.context.menu", actions).component
        }
      }
    }

    fun realizeVisibleItems(relativeTo: JComponent, visibleRect: Rectangle): Boolean {
      if (realizedItemCount >= items.size || visibleRect.isEmpty) return false

      val itemsComponent = if (realRows) rowsPanel else list
      val rowHeight = estimatedRowHeight()
      val itemsTop = SwingUtilities.convertPoint(itemsComponent, Point(), relativeTo).y
      val itemsBottom = itemsTop.toLong() + estimatedItemsHeight(items.size, rowHeight)
      if (visibleRect.y.toLong() >= itemsBottom || visibleRect.y + visibleRect.height <= itemsTop) return false

      val visibleItemCount = ((visibleRect.y + visibleRect.height - itemsTop).coerceAtLeast(0) + rowHeight - 1) / rowHeight
      val targetItemCount = roundUpToChunk(visibleItemCount)
        .coerceAtMost(items.size)
      if (targetItemCount <= realizedItemCount) return false

      realizeThrough(targetItemCount)
      return true
    }

    private fun realizeNextChunk(): Boolean {
      if (realizedItemCount >= items.size) return false
      realizeThrough((realizedItemCount + REALIZATION_CHUNK_SIZE).coerceAtMost(items.size))
      return true
    }

    private fun realizeThrough(targetItemCount: Int) {
      if (!realRows) {
        for (index in realizedItemCount until targetItemCount) {
          model.addElement(items[index])
        }
      }
      realizedItemCount = targetItemCount
      updateUnrealizedItemsSpacer()
    }

    private fun replaceRealizedItems(itemCount: Int) {
      if (!realRows) {
        model.removeAllElements()
        for (index in 0 until itemCount) {
          model.addElement(items[index])
        }
      }
      realizedItemCount = itemCount
      updateUnrealizedItemsSpacer()
    }

    private fun updateUnrealizedItemsSpacer() {
      val unrealizedItemCount = items.size - realizedItemCount
      val unrealizedHeaderCount = categoryStartIndices.count { it >= realizedItemCount }
      val unrealizedComponentCount = unrealizedItemCount + unrealizedHeaderCount
      val unrealizedGapCount = if (!realRows || unrealizedComponentCount == 0) {
        0
      }
      else if (rowsPanel.componentCount == 0) {
        unrealizedComponentCount - 1
      }
      else {
        unrealizedComponentCount
      }
      val unrealizedHeight = (unrealizedItemCount.toLong() * estimatedRowHeight() +
                              unrealizedHeaderCount.toLong() * JBUI.scale(SECTION_HEADER_HEIGHT) +
                              unrealizedGapCount.toLong() * JBUI.scale(ROW_GAP))
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
      val spacerSize = Dimension(0, unrealizedHeight)
      if (unrealizedItemsSpacer.preferredSize != spacerSize) {
        unrealizedItemsSpacer.preferredSize = spacerSize
        unrealizedItemsSpacer.revalidate()
      }
    }

    private fun estimatedItemsHeight(itemCount: Int, rowHeight: Int): Long {
      val headerCount = categoryStartIndices.count { it in 0 until itemCount }
      val componentCount = itemCount + headerCount
      val gapCount = if (realRows) (componentCount - 1).coerceAtLeast(0) else 0
      return itemCount.toLong() * rowHeight +
             headerCount.toLong() * JBUI.scale(SECTION_HEADER_HEIGHT) +
             gapCount.toLong() * JBUI.scale(ROW_GAP)
    }

    private fun updateCategoryIndexes() {
      if (categoryGroups.isEmpty() || items.isEmpty()) {
        categoryGroupsByPluginId = emptyMap()
        categoryStartIndices = IntArray(0)
        return
      }

      val groupsByCategory = categoryGroups.associateBy(BundledPluginCategoryGroupState::category)
      val groupIndices = categoryGroups.withIndex().associate { (index, group) -> group.category to index }
      val groupsByPluginId = HashMap<PluginId, BundledPluginCategoryGroupState>(items.size)
      val startIndices = IntArray(categoryGroups.size) { -1 }
      items.forEachIndexed { itemIndex, item ->
        val category = bundledPluginCategory(item.searchCategory)
        val group = groupsByCategory[category] ?: return@forEachIndexed
        groupsByPluginId[item.pluginId] = group
        val groupIndex = groupIndices.getValue(category)
        if (startIndices[groupIndex] < 0) startIndices[groupIndex] = itemIndex
      }
      categoryGroupsByPluginId = groupsByPluginId
      categoryStartIndices = startIndices.filter { it >= 0 }.toIntArray()
    }

    fun doLayout() {
      component.doLayout()
      headerSlot.doLayout()
      header.doLayout()
      titleAndStatus.doLayout()
      rowsPanel.doLayout()
    }

    private fun updateTitlePresentation(availableWidth: Int) {
      if (availableWidth <= 0) {
        titleLabel.text = fullTitle
        titleLabel.toolTipText = null
        return
      }

      val statusWidth = statusLabel.preferredSize.width + JBUI.scale(SECTION_HEADER_TEXT_GAP)
      val displayedTitle = shortenTextWithEllipsis(
        text = fullTitle,
        minTextSuffixLength = 0,
        maxTextPrefixRatio = 1.0f,
        maxTextWidth = (availableWidth - statusWidth).coerceAtLeast(0),
        getTextWidth = titleLabel.getFontMetrics(titleLabel.font)::stringWidth,
      )
      titleLabel.text = displayedTitle
      titleLabel.setToolTipText(fullTitle.takeIf { displayedTitle != fullTitle }?.let(HtmlChunk::text))
    }

    fun realizedItems(): List<PluginItemState> = items.subList(0, realizedItemCount)

    fun firstRealRowOccurrence(): PluginOccurrenceId? = realRowComponents.keys.firstOrNull()

    fun keyboardNavigationComponents(): List<JComponent> = buildList {
      val headerButton = fullHeaderButton.focusComponent
      if (headerButton.isFocusable && headerButton.isEnabled) add(headerButton)
      val rowAndCategoryTargets = HashSet(realRowComponents.values)
      categoryHeaderViews.values.mapTo(rowAndCategoryTargets) { it.component }
      for (component in rowsPanel.components) {
        if (component is JComponent && component in rowAndCategoryTargets) add(component)
      }
      if (expansionRow.isVisible) add(expansionRow.focusComponent)
      if (marketplaceLinkPanel?.isVisible == true) add(checkNotNull(marketplaceLink))
    }

    fun occurrenceOf(component: Component): PluginOccurrenceId? =
      realRowComponents.entries.firstOrNull { it.value === component }?.key

    fun focusTraversalComponents(activeRow: PluginRow?): List<Component> {
      val result = ArrayList<Component>()
      val activeOccurrence = realRowComponents.entries.firstOrNull { it.value === activeRow?.component }?.key
      if (retryLink.parent != null) result.add(retryLink)
      if (activeOccurrence != null) {
        val category = categoryGroupsByPluginId[activeOccurrence.pluginId]?.category
        if (category != null) {
          categoryPromotionPanels[category]?.let { addFocusableDescendants(it, result) }
        }
        result.add(checkNotNull(activeRow).component)
      }
      return result.filter { it.isFocusable && it.isEnabled && it.isVisible }
    }

    fun setDividerVisible(visible: Boolean) {
      val desiredBorder = dividerBorder.takeIf { visible }
      if (component.border !== desiredBorder) {
        component.border = desiredBorder
      }
    }

    fun setRealRows(bindings: List<PluginRowBinding<PluginRow>>) {
      if (!realRows) return
      realRowComponents.clear()
      val displayedCategories = HashSet<String>()
      val desiredComponents = ArrayList<JComponent>(bindings.size + categoryGroups.size)
      bindings.forEach { binding ->
        val group = categoryGroupsByPluginId[binding.occurrenceId.pluginId]
        if (group != null && displayedCategories.add(group.category)) {
          val headerView = categoryHeaderViews.getOrPut(group.category) {
            CategoryHeaderView(onBundledCategoryAction)
          }
          headerView.render(group)
          desiredComponents.add(headerView.component)
          categoryPromotionPanel(group.category)?.let(desiredComponents::add)
        }
        val rowComponent = binding.row.component
        realRowComponents[binding.occurrenceId] = rowComponent
        desiredComponents.add(rowComponent)
      }
      categoryHeaderViews.keys.filter { it !in displayedCategories }.forEach { category ->
        categoryHeaderViews.remove(category)
      }
      reconcileRowComponents(desiredComponents)
      updateUnrealizedItemsSpacer()
    }

    private fun reconcileRowComponents(desiredComponents: List<JComponent>) {
      val currentComponents = rowsPanel.components
      val currentIsDesiredPrefix = currentComponents.size <= desiredComponents.size && currentComponents.indices.all { index ->
        currentComponents[index] === desiredComponents[index]
      }
      if (currentIsDesiredPrefix) {
        for (index in currentComponents.size until desiredComponents.size) {
          rowsPanel.add(desiredComponents[index])
        }
        return
      }

      rowsPanel.removeAll()
      desiredComponents.forEach(rowsPanel::add)
    }

    private fun categoryPromotionPanel(category: String): JComponent? {
      categoryPromotionPanels[category]?.let { return it }
      if (category in categoriesWithoutPromotion) return null
      val panel = createBundledCategoryPromotion(category)
      if (panel == null) {
        categoriesWithoutPromotion.add(category)
      }
      else {
        categoryPromotionPanels[category] = panel
      }
      return panel
    }

    fun headerBounds(relativeTo: JComponent): Rectangle {
      return SwingUtilities.convertRectangle(headerSlot, Rectangle(0, 0, headerSlot.width, headerSlot.height), relativeTo)
    }

    fun hasItemsBehindHeader(relativeTo: JComponent, viewTop: Int, headerHeight: Int): Boolean {
      if (realizedItemCount == 0) return false
      val itemsComponent = if (realRows) rowsPanel else list
      val itemsBounds = SwingUtilities.convertRectangle(
        itemsComponent,
        Rectangle(0, 0, itemsComponent.width, itemsComponent.height),
        relativeTo,
      )
      val headerBottom = viewTop + headerHeight
      return itemsBounds.y < headerBottom && itemsBounds.y + itemsBounds.height > viewTop
    }

    val headerPreferredHeight: Int
      get() = header.preferredSize.height

    fun moveHeaderTo(host: JPanel) {
      if (header.parent === host) return

      moveHeaderPreservingFocus {
        headerSlot.preferredSize = header.preferredSize
        headerSlot.remove(header)
        host.removeAll()
        host.add(header, BorderLayout.NORTH)
        headerSlot.revalidate()
        host.revalidate()
      }
    }

    fun moveHeaderBack(host: JPanel) {
      if (header.parent === headerSlot) return

      moveHeaderPreservingFocus {
        host.remove(header)
        headerSlot.add(header)
        headerSlot.preferredSize = null
        host.revalidate()
        headerSlot.revalidate()
      }
    }

    private fun moveHeaderPreservingFocus(move: () -> Unit) {
      val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        ?.takeIf { focusOwner -> SwingUtilities.isDescendingFrom(focusOwner, header) }
      val hadKeyboardFocus = fullHeaderButton.hasKeyboardFocus
      move()
      if (focusOwner != null) {
        fullHeaderButton.restoreFocus(focusOwner, hadKeyboardFocus)
      }
    }

    private fun roundUpToChunk(itemCount: Int): Int {
      return ((itemCount + REALIZATION_CHUNK_SIZE - 1) / REALIZATION_CHUNK_SIZE) * REALIZATION_CHUNK_SIZE
    }

    fun firstVisibleOccurrence(relativeTo: JComponent, visibleRect: Rectangle): OccurrenceBounds? {
      if (realRows) {
        return realRowComponents.asSequence()
          .mapNotNull { (occurrenceId, component) ->
            val bounds = SwingUtilities.convertRectangle(component, Rectangle(0, 0, component.width, component.height), relativeTo)
            bounds.takeIf { it.intersects(visibleRect) }?.let { OccurrenceBounds(occurrenceId, it) }
          }
          .minByOrNull { it.bounds.y }
      }
      if (model.isEmpty) return null

      val listBounds = SwingUtilities.convertRectangle(list, Rectangle(0, 0, list.width, list.height), relativeTo)
      if (!listBounds.intersects(visibleRect)) return null

      val firstVisiblePoint = SwingUtilities.convertPoint(
        relativeTo,
        Point(visibleRect.x, visibleRect.y.coerceAtLeast(listBounds.y)),
        list,
      )
      val index = list.locationToIndex(firstVisiblePoint)
      if (index < 0) return null

      val bounds = list.getCellBounds(index, index) ?: return null
      val relativeBounds = SwingUtilities.convertRectangle(list, bounds, relativeTo)
      if (!relativeBounds.intersects(visibleRect)) return null
      return OccurrenceBounds(PluginOccurrenceId(id, model.get(index).pluginId), relativeBounds)
    }

    fun occurrenceBounds(occurrenceId: PluginOccurrenceId, relativeTo: JComponent): Rectangle? {
      if (occurrenceId.sectionId != id) return null
      if (realRows) {
        val component = realRowComponents[occurrenceId] ?: return null
        return SwingUtilities.convertRectangle(component, Rectangle(0, 0, component.width, component.height), relativeTo)
      }
      val index = model.indexOfPlugin(occurrenceId.pluginId)
      if (index < 0) return null
      val bounds = list.getCellBounds(index, index) ?: return null
      return SwingUtilities.convertRectangle(list, bounds, relativeTo)
    }

    private fun DefaultListModel<PluginItemState>.indexOfPlugin(pluginId: PluginId?): Int {
      if (pluginId == null) return -1
      for (index in 0 until size) {
        if (get(index).pluginId == pluginId) return index
      }
      return -1
    }

    private fun estimatedRowHeight(): Int {
      if (!realRows) return list.fixedCellHeight
      return realRowComponents.values.firstOrNull()?.preferredSize?.height?.takeIf { it > 0 }
             ?: JBUI.scale(REAL_ROW_ESTIMATED_HEIGHT)
    }
  }

  internal class SectionHeaderButton(
    isFooter: Boolean = false,
    onExpansionVisibilityChanged: ((Boolean) -> Unit)? = null,
    private val onToggle: () -> Unit,
  ) : SelectablePanel() {
    private var restoringMouseFocus = false
    private val toggleButton = object : JToggleButton() {
      override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext == null) {
          accessibleContext = object : AccessibleJToggleButton() {
            override fun getAccessibleRole(): AccessibleRole =
              if (isEnabled) AccessibleRole.TOGGLE_BUTTON else AccessibleRole.PANEL

            override fun getAccessibleStateSet(): AccessibleStateSet {
              return super.getAccessibleStateSet().apply {
                if (isEnabled) add(if (isSelected) AccessibleState.EXPANDED else AccessibleState.COLLAPSED)
              }
            }
          }
        }
        return accessibleContext
      }
    }

    val focusComponent: JComponent = toggleButton
    var hasKeyboardFocus: Boolean = false
      private set

    init {
      if (!isFooter) {
        val fixedHeight = JBUI.scale(SECTION_HEADER_HEIGHT)
        preferredSize = Dimension(0, fixedHeight)
        minimumSize = Dimension(0, fixedHeight)
        maximumSize = Dimension(Int.MAX_VALUE, fixedHeight)
      }
      toggleButton.layout = BorderLayout()
      toggleButton.addActionListener { onToggle() }
      configureSectionButton(this, toggleButton, isFooter, onExpansionVisibilityChanged, ::consumeMouseFocusRestore) {
        hasKeyboardFocus = it
      }
    }

    fun restoreFocus(focusOwner: Component, hadKeyboardFocus: Boolean) {
      restoringMouseFocus = !hadKeyboardFocus
      IdeFocusManager.getGlobalInstance().requestFocus(focusOwner, false)
    }

    private fun consumeMouseFocusRestore(): Boolean {
      val restoring = restoringMouseFocus
      restoringMouseFocus = false
      return restoring
    }

    override fun doLayout() {
      super.doLayout()
      toggleButton.doLayout()
    }

    fun addContent(component: Component, constraints: String) {
      toggleButton.add(component, constraints)
    }

    fun setPresentation(enabled: Boolean, selected: Boolean, accessibleName: @Nls String) {
      toggleButton.isEnabled = enabled
      toggleButton.isFocusable = enabled
      toggleButton.isSelected = selected
      toggleButton.accessibleContext.accessibleName = accessibleName
    }

    fun forwardMouseEventsFromChildren() {
      toggleButton.components.forEach(::forwardMouseEvents)
    }

    private fun forwardMouseEvents(component: Component) {
      component.addMouseListener(object : MouseAdapter() {
        override fun mouseEntered(event: MouseEvent) {
          toggleButton.model.isRollover = true
        }

        override fun mouseExited(event: MouseEvent) {
          val point = SwingUtilities.convertPoint(component, event.point, toggleButton)
          toggleButton.model.isRollover = toggleButton.contains(point)
        }

        override fun mousePressed(event: MouseEvent) = forward(event)

        override fun mouseReleased(event: MouseEvent) = forward(event)

        private fun forward(event: MouseEvent) {
          toggleButton.dispatchEvent(SwingUtilities.convertMouseEvent(component, event, toggleButton))
        }
      })
      component.addMouseMotionListener(object : MouseMotionAdapter() {
        override fun mouseDragged(event: MouseEvent) {
          toggleButton.dispatchEvent(SwingUtilities.convertMouseEvent(component, event, toggleButton))
        }
      })
      if (component is Container) component.components.forEach(::forwardMouseEvents)
    }
  }

  private class CategoryHeaderView(
    private val onAction: (BundledPluginCategoryGroupState) -> Unit,
  ) {
    private var state: BundledPluginCategoryGroupState? = null
    private val titleLabel = JBLabel().apply {
      font = font.deriveFont(Font.BOLD)
      foreground = UIUtil.getContextHelpForeground()
    }
    private val categoryAction = object : DumbAwareAction() {
      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

      override fun update(event: AnActionEvent) {
        event.presentation.text = state?.let(::categoryActionText)
      }

      override fun actionPerformed(event: AnActionEvent) {
        state?.let(onAction)
      }
    }
    private val moreActionsGroup = DefaultActionGroup(categoryAction).apply {
      isPopup = true
      templatePresentation.text = IdeBundle.message("inline.actions.more.actions.text")
      templatePresentation.icon = AllIcons.Actions.More
      templatePresentation.putClientProperty(ActionUtil.HIDE_DROPDOWN_ICON, true)
    }
    private val moreButton = ActionButton(
      moreActionsGroup,
      moreActionsGroup.templatePresentation.clone(),
      CATEGORY_ACTIONS_PLACE,
      ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE,
    )
    val component: JComponent = SelectablePanel().apply {
      layout = BorderLayout()
      isOpaque = false
      isFocusable = true
      selectionArc = JBUI.scale(PLUGIN_CARD_SELECTION_ARC)
      selectionInsets = JBUI.insets(
        SECTION_HEADER_HOVER_TOP_INSET,
        SECTION_HEADER_HOVER_HORIZONTAL_INSET,
        SECTION_HEADER_HOVER_BOTTOM_INSET,
        SECTION_HEADER_HOVER_HORIZONTAL_INSET,
      )
      border = JBUI.Borders.empty(
        SECTION_HEADER_TOP_INSET,
        SECTION_HEADER_LEFT_INSET,
        SECTION_HEADER_BOTTOM_INSET,
        SECTION_HEADER_RIGHT_INSET,
      )
      add(titleLabel, BorderLayout.CENTER)
      add(JPanel(GridBagLayout()).apply {
        isOpaque = false
        add(moreButton)
      }, BorderLayout.EAST)
      val fixedHeight = JBUI.scale(SECTION_HEADER_HEIGHT)
      preferredSize = Dimension(0, fixedHeight)
      minimumSize = Dimension(0, fixedHeight)
      maximumSize = Dimension(Int.MAX_VALUE, fixedHeight)
      accessibleContext.accessibleDescription = moreActionsGroup.templatePresentation.text
      addFocusListener(object : FocusAdapter() {
        override fun focusGained(event: FocusEvent) {
          selectionColor = sectionHighlightColor().takeIf { event.cause != FocusEvent.Cause.MOUSE_EVENT }
        }

        override fun focusLost(event: FocusEvent) {
          selectionColor = null
        }
      })
      addKeyListener(object : KeyAdapter() {
        override fun keyPressed(event: KeyEvent) {
          if (event.isConsumed || event.modifiersEx != 0) return
          if (event.keyCode == KeyEvent.VK_ENTER || event.keyCode == KeyEvent.VK_SPACE) {
            event.consume()
            selectionColor = sectionHighlightColor()
            moreButton.click()
          }
        }
      })
    }

    fun render(state: BundledPluginCategoryGroupState) {
      this.state = state
      titleLabel.text = state.category
      component.accessibleContext.accessibleName = state.category
    }

    private fun categoryActionText(state: BundledPluginCategoryGroupState): @Nls String {
      return IdeBundle.message(
        when (state.action) {
          BundledPluginCategoryAction.EnableAll -> "plugins.configurable.enable.all"
          BundledPluginCategoryAction.DisableAll -> "plugins.configurable.disable.all"
        }
      )
    }
  }

  private class SectionPanel : JPanel(BorderLayout()) {
    override fun getMinimumSize(): Dimension {
      return super.getMinimumSize().apply { height = preferredSize.height }
    }
  }

  private class StickyHeaderHost : JPanel(BorderLayout()) {
    private var headerHeight: Int = 0

    var showDivider: Boolean = false
      set(value) {
        if (field == value) return
        field = value
        repaint()
      }

    var showGradient: Boolean = false
      set(value) {
        if (field == value) return
        field = value
        repaint()
      }

    init {
      isOpaque = false
    }

    fun updateOverflow(headerHeight: Int) {
      if (this.headerHeight == headerHeight) return
      this.headerHeight = headerHeight
      revalidate()
      repaint()
    }

    override fun contains(x: Int, y: Int): Boolean {
      return y < headerHeight && super.contains(x, y)
    }

    override fun paintComponent(g: Graphics) {
      super.paintComponent(g)
      if (headerHeight <= 0) return

      g.useCopy { graphics ->
        graphics.color = background
        graphics.fillRect(0, 0, width, headerHeight)
        val gradientHeight = (height - headerHeight).coerceAtLeast(0)
        if (showGradient && gradientHeight > 0) {
          val gradientColor = background
          graphics.paint = GradientPaint(
            0f,
            headerHeight.toFloat(),
            gradientColor,
            0f,
            height.toFloat(),
            ColorUtil.toAlpha(gradientColor, 0),
          )
          graphics.fillRect(0, headerHeight, width, gradientHeight)
        }
      }
    }

    override fun paintChildren(g: Graphics) {
      super.paintChildren(g)
      if (!showDivider) return

      val dividerHeight = JBUI.scale(1)
      val oldColor = g.color
      g.color = JBColor.border()
      g.fillRect(0, headerHeight - dividerHeight, width, dividerHeight)
      g.color = oldColor
    }
  }

  companion object {
    private fun configureSectionButton(
      panel: SelectablePanel,
      button: AbstractButton,
      isFooter: Boolean,
      onExpansionVisibilityChanged: ((Boolean) -> Unit)? = null,
      consumeMouseFocusRestore: (() -> Boolean)? = null,
      onKeyboardFocusChanged: ((Boolean) -> Unit)? = null,
    ) {
      panel.layout = BorderLayout()
      panel.isOpaque = false
      panel.selectionArc = JBUI.scale(PLUGIN_CARD_SELECTION_ARC)
      panel.selectionInsets = JBUI.insets(
        if (isFooter) 0 else SECTION_HEADER_HOVER_TOP_INSET,
        SECTION_HEADER_HOVER_HORIZONTAL_INSET,
        if (isFooter) 0 else SECTION_HEADER_HOVER_BOTTOM_INSET,
        SECTION_HEADER_HOVER_HORIZONTAL_INSET,
      )
      if (isFooter) panel.preferredHeight = JBUI.scale(SECTION_FOOTER_HEIGHT)
      val contentBorder = JBUI.Borders.empty(
        if (isFooter) 0 else SECTION_HEADER_TOP_INSET,
        SECTION_HEADER_LEFT_INSET,
        if (isFooter) 0 else SECTION_HEADER_BOTTOM_INSET,
        SECTION_HEADER_RIGHT_INSET,
      )
      var focusVisible = false

      fun updatePresentation() {
        val showFocus = button.isEnabled && focusVisible
        val showHighlight = button.isEnabled && (showFocus || button.model.isRollover)
        panel.selectionColor = if (showHighlight) sectionHighlightColor() else null
        val cursor = if (button.isEnabled) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
        panel.cursor = cursor
        button.cursor = cursor
        onExpansionVisibilityChanged?.invoke(showHighlight || (button.isEnabled && button.isSelected))
        onKeyboardFocusChanged?.invoke(showFocus)
      }

      button.apply {
        isOpaque = false
        isContentAreaFilled = false
        isFocusPainted = false
        isBorderPainted = false
        border = contentBorder
        isRolloverEnabled = true
        getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACTIVATE_SECTION_BUTTON)
        actionMap.put(ACTIVATE_SECTION_BUTTON, object : AbstractAction() {
          override fun actionPerformed(event: java.awt.event.ActionEvent) = doClick()
        })
        addKeyListener(object : KeyAdapter() {
          override fun keyPressed(event: KeyEvent) {
            if (event.isConsumed || event.modifiersEx != 0 || !isEnabled) return
            val arrow = event.keyCode == KeyEvent.VK_LEFT || event.keyCode == KeyEvent.VK_RIGHT
            if (arrow && isFooter) return
            if (arrow || event.keyCode == KeyEvent.VK_ENTER || event.keyCode == KeyEvent.VK_SPACE) {
              if (isFocusOwner && !focusVisible) {
                focusVisible = true
                updatePresentation()
              }
              if (arrow) {
                event.consume()
                if (isSelected != (event.keyCode == KeyEvent.VK_RIGHT)) doClick(0)
              }
            }
          }
        })
        model.addChangeListener { updatePresentation() }
        addFocusListener(object : FocusAdapter() {
          override fun focusGained(event: FocusEvent) {
            val mouseFocusRestored = consumeMouseFocusRestore?.invoke() == true && event.cause == FocusEvent.Cause.UNKNOWN
            focusVisible = event.cause != FocusEvent.Cause.MOUSE_EVENT && !mouseFocusRestored
            updatePresentation()
          }

          override fun focusLost(event: FocusEvent) {
            focusVisible = false
            updatePresentation()
          }
        })
      }
      panel.add(button, BorderLayout.CENTER)
      updatePresentation()
    }

    private fun sectionHighlightColor() = ColorUtil.alphaBlending(ListPluginComponent.HOVER_COLOR, PluginManagerConfigurable.MAIN_BG_COLOR)

    private fun addFocusableDescendants(component: Component, result: MutableList<Component>) {
      if (!component.isVisible) return
      if (component.isFocusable && component.isEnabled) result.add(component)
      if (component is Container) component.components.forEach { addFocusableDescendants(it, result) }
    }

    private const val ACTIVATE_SECTION_BUTTON: String = "activate-section-button"
    private const val DETAILS_MIN_WIDTH: Int = 220
    private const val OPERATION_STATUS_MAX_WIDTH: Int = 260
    private const val CATEGORY_ACTIONS_PLACE: String = "UnifiedPluginsBundledCategory"
    private const val ERROR_INSET: Int = 10
    private const val ERROR_LEFT_INSET: Int = 16
    private const val ERROR_RETRY_GAP: Int = 8
    private const val PLUGIN_LIST_MIN_WIDTH: Int = 280
    private const val PLUGIN_LIST_DEFAULT_WIDTH: Int = 350
    private const val SPLIT_PROPORTION_KEY: String = "UnifiedPluginsPage.SplitProportion"
    private const val SPLIT_STORAGE_DEFAULT_PROPORTION: Float = 0f
    private const val REALIZATION_CHUNK_SIZE: Int = 100
    private const val RESULTS_ANNOUNCEMENT_DELAY_MS: Int = 250
    private const val REAL_ROW_ESTIMATED_HEIGHT: Int = 80
    private const val SEARCH_COMPONENT_WIDTH: Int = 340
    private const val SEARCH_HISTORY_PROPERTY: String = "UnifiedPluginsSearchHistory"
    private const val SECTION_GAP: Int = 8
    private const val SECTION_FOOTER_HEIGHT: Int = 24
    internal const val ROW_GAP: Int = 4
    private const val SECTION_HEADER_BOTTOM_INSET: Int = 4
    internal const val EXPANSION_CONTROL_GAP: Int = 2
    private const val SECTION_HEADER_HEIGHT: Int = 40
    private const val SECTION_HEADER_LEFT_INSET: Int = 16
    private const val SECTION_HEADER_RIGHT_INSET: Int = 12
    private const val SECTION_HEADER_HOVER_HORIZONTAL_INSET: Int = 8
    private const val SECTION_HEADER_HOVER_TOP_INSET: Int = 8
    private const val SECTION_HEADER_HOVER_BOTTOM_INSET: Int = 4
    internal const val SECTION_HEADER_TEXT_GAP: Int = 6
    private const val PLUGIN_CARD_SELECTION_ARC: Int = 8
    private const val SECTION_HEADER_TOP_INSET: Int = 8
    private const val STATIC_ROW_HEIGHT: Int = 36
    private const val STICKY_HEADER_GRADIENT_HEIGHT: Int = 8

  }

  private fun defaultListProportion(availableWidth: Int): Float {
    val listWidth = minOf(availableWidth / 2f, JBUI.scale(PLUGIN_LIST_DEFAULT_WIDTH).toFloat())
    return listWidth / availableWidth
  }

  private fun SectionView?.orEmptyRealizedItems(): List<PluginItemState> = this?.realizedItems().orEmpty()

  private data class OccurrenceBounds(
    val id: PluginOccurrenceId,
    val bounds: Rectangle,
  )

  private data class ViewportAnchor(
    val id: PluginOccurrenceId,
    val offsetFromViewport: Int,
  )

  private data class ResultsAnnouncementSignature(
    val queryRevision: Long,
    val sections: List<SectionAnnouncementSignature>,
    val bundleCount: Int,
  )

  private data class SectionAnnouncementSignature(
    val id: PluginSectionId,
    val count: Int?,
    val status: PluginSectionStatus,
  )

  private class ScrollContainerLayout(
    private val scrollPane: JBScrollPane,
  ) : LayoutManager {
    override fun addLayoutComponent(name: String?, component: Component?) = Unit

    override fun removeLayoutComponent(component: Component?) = Unit

    override fun preferredLayoutSize(parent: Container): Dimension = scrollPane.preferredSize

    override fun minimumLayoutSize(parent: Container): Dimension = scrollPane.minimumSize

    override fun layoutContainer(parent: Container) {
      scrollPane.setBounds(0, 0, parent.width, parent.height)
    }
  }
}

internal fun pluginResultsAnnouncement(state: UnifiedPluginsPageState): @Nls String {
  if (state.sections.any { it.status is PluginSectionStatus.Loading }) {
    return IdeBundle.message("plugins.configurable.results.loading")
  }
  val error = state.sections.firstNotNullOfOrNull { section ->
    when (val status = section.status) {
      is PluginSectionStatus.Degraded -> status.error.message
      is PluginSectionStatus.Failed -> status.error.message
      is PluginSectionStatus.Loading, PluginSectionStatus.Ready -> null
    }
  }
  if (error != null) return error

  val resultCount = state.sections.sumOf { it.items.size }
  if (state.bundles.isNotEmpty()) {
    return IdeBundle.message("plugin.bundles.results.updated", resultCount, state.bundles.size)
  }
  return IdeBundle.message("plugins.configurable.results.updated", resultCount)
}
