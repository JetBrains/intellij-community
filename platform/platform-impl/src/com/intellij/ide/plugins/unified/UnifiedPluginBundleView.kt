// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleId
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.PluginNode
import com.intellij.ide.plugins.UnifiedPluginBundleItem
import com.intellij.ide.plugins.UnifiedPluginsPageDensityVariant
import com.intellij.ide.plugins.newui.ListPluginComponent
import com.intellij.ide.plugins.newui.PluginLogo
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.UnifiedPluginRowMetrics
import com.intellij.ide.plugins.unified.UnifiedPluginsPageView.Companion.EXPANSION_CONTROL_GAP
import com.intellij.ide.plugins.unified.UnifiedPluginsPageView.Companion.ROW_GAP
import com.intellij.ide.plugins.unified.UnifiedPluginsPageView.Companion.SECTION_HEADER_TEXT_GAP
import com.intellij.ide.plugins.unified.UnifiedPluginsPageView.SectionHeaderButton
import com.intellij.internal.inspector.PropertyBean
import com.intellij.internal.inspector.UiInspectorContextProvider
import com.intellij.internal.inspector.UiInspectorUtil
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.shortenPluginSourceNameForLabel
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.JBColor
import com.intellij.ui.RoundedIcon
import com.intellij.ui.border.CustomLineBorder
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.ListLayout
import com.intellij.ui.components.panels.ListLayout.GrowPolicy
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.util.IconUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Font
import java.awt.LayoutManager
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.Icon
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.OverlayLayout
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.text.View
import kotlin.math.ceil

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class UnifiedPluginBundleSectionView @RequiresEdt constructor(
  private val density: UnifiedPluginsPageDensityVariant,
  private val select: (PluginBundleId?) -> Unit,
  private val rowsChanged: () -> Unit,
) {
  private val metrics = UnifiedPluginRowMetrics.forCompactRows(density.compactRows)
  private val title = JBLabel(IdeBundle.message("plugin.bundles.section.title")).apply { font = font.deriveFont(Font.BOLD) }
  private val countLabel = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
  private val expansionText = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
  private val expansionIcon = JBLabel()
  private val headerExpansion = JPanel(HorizontalLayout(EXPANSION_CONTROL_GAP)).apply {
    isOpaque = false
    isVisible = false
    border = JBUI.Borders.emptyLeft(SECTION_HEADER_TEXT_GAP)
    add(expansionText)
    add(expansionIcon)
  }
  private val contents = JPanel(ListLayout.vertical(ROW_GAP)).apply { isOpaque = false }
  private val rows = LinkedHashMap<PluginBundleId, Row>()
  private var expanded = false
  private var items = emptyList<UnifiedPluginBundleItem>()
  private var selected: PluginBundleId? = null
  private var members = BundleMemberModels()
  private val header = SectionHeaderButton(onExpansionVisibilityChanged = { headerExpansion.isVisible = it }, onToggle = ::toggle)
    .apply {
      addContent(JPanel(HorizontalLayout(SECTION_HEADER_TEXT_GAP)).apply {
        isOpaque = false
        add(title)
        add(countLabel)
      }, BorderLayout.CENTER)
      addContent(headerExpansion, BorderLayout.EAST)
      forwardMouseEventsFromChildren()
    }
  private val footerText = JBLabel().apply {
    foreground = UIUtil.getContextHelpForeground()
    horizontalTextPosition = SwingConstants.LEADING
    iconTextGap = JBUI.scale(EXPANSION_CONTROL_GAP)
  }
  private val footer = SectionHeaderButton(isFooter = true, onToggle = ::toggle).apply {
    addContent(footerText, BorderLayout.CENTER)
    forwardMouseEventsFromChildren()
  }
  private val footerPanel = JPanel(BorderLayout()).apply {
    isOpaque = false
    border = JBUI.Borders.emptyTop(ROW_GAP)
    add(footer)
  }
  private val divider = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)

  val component: JComponent = JPanel(BorderLayout()).apply {
    isOpaque = false
    accessibleContext.accessibleName = title.text
    add(header, BorderLayout.NORTH)
    add(contents, BorderLayout.CENTER)
    add(footerPanel, BorderLayout.SOUTH)
  }

  fun setDividerVisible(visible: Boolean) {
    val border = divider.takeIf { visible }
    if (component.border !== border) component.border = border
  }

  private fun toggle() {
    expanded = !expanded
    val nextSelection = selected?.takeIf { id -> expanded || items.take(density.collapsedItemLimit).any { it.id == id } }
    if (nextSelection != selected) select(nextSelection)
    else {
      render(items, selected, members)
      rowsChanged()
    }
  }

  @RequiresEdt
  fun render(items: List<UnifiedPluginBundleItem>, selected: PluginBundleId?, members: BundleMemberModels) {
    this.items = items
    this.selected = selected
    this.members = members
    val displayedCount = minOf(items.size, PluginSectionState.MAX_DISPLAYED_ITEM_COUNT)
    val visible = items.take(if (expanded) displayedCount else minOf(displayedCount, density.collapsedItemLimit))
    val previous = rows.values.map { it.panel }
    val updated = visible.associateTo(LinkedHashMap()) { item -> item.id to (rows[item.id] ?: Row(item.id)) }
    rows.clear()
    rows.putAll(updated)
    if (previous != rows.values.map { it.panel }) {
      contents.removeAll()
      rows.values.forEach { contents.add(it.panel) }
    }
    visible.forEach { item -> rows.getValue(item.id).render(item, selected == item.id, members) }
    val canExpand = displayedCount > density.collapsedItemLimit
    countLabel.text = if (items.size > displayedCount) IdeBundle.message("plugins.configurable.count.more", displayedCount)
                      else items.size.toString()
    expansionText.text = IdeBundle.message(if (expanded) "plugins.configurable.show.less" else "plugins.configurable.show.more")
    expansionIcon.icon = if (expanded) AllIcons.General.ChevronUp else AllIcons.General.ChevronDown
    val name = listOfNotNull(countLabel.text, expansionText.text.takeIf { canExpand }).fold(title.text) { name, part ->
      IdeBundle.message("plugins.configurable.section.header.accessible.name", name, part)
    }
    header.setPresentation(canExpand, expanded, name)
    footerPanel.isVisible = canExpand
    footerText.text = if (!expanded && items.size == displayedCount) {
      IdeBundle.message("plugins.configurable.show.hidden.row", items.size - visible.size)
    }
    else expansionText.text
    footerText.icon = expansionIcon.icon
    footer.setPresentation(canExpand, expanded, footerText.text)
    component.revalidate()
    component.repaint()
  }

  fun keyboardRows(): List<JComponent> = buildList {
    if (header.focusComponent.isEnabled) add(header.focusComponent)
    rows.values.mapTo(this) { it.button }
    if (footerPanel.isVisible) add(footer.focusComponent)
  }

  fun focusRow(id: PluginBundleId?): JComponent? = rows[id]?.button ?: rows.values.firstOrNull()?.button

  private inner class Row(private val id: PluginBundleId) {
    private val iconSize = (PluginLogo.height() * density.pluginIconScale).toInt()
    private val artwork = JBLabel().apply { verticalAlignment = SwingConstants.TOP }
    private val hoverInsets = JBUI.insets(0, 8)
    private val gradient = JBLabel().apply {
      horizontalAlignment = SwingConstants.LEFT
      verticalAlignment = SwingConstants.TOP
      preferredSize = Dimension()
      minimumSize = Dimension()
    }
    private val gradientPanel = JPanel(BorderLayout()).apply {
      isOpaque = false
      alignmentX = 0f
      alignmentY = 0f
      border = JBUI.Borders.empty(hoverInsets)
      add(gradient, BorderLayout.CENTER)
    }
    private val nameLabel = bundleLabel()
    private val vendor = bundleLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val thumbnails = JPanel(HorizontalLayout(JBUI.scale(3), SwingConstants.CENTER)).apply { isOpaque = false }
    private val inset = metrics.contentBorder()
    private val content = JPanel(BorderLayout(JBUI.scale(metrics.iconGap), 0)).apply {
      isOpaque = false
      add(JPanel(BorderLayout()).apply {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(iconSize), JBUI.scale(metrics.coreHeight))
        add(artwork, BorderLayout.CENTER)
      }, BorderLayout.WEST)
      add(JPanel(ListLayout.vertical(metrics.textGap)).apply {
        isOpaque = false
        add(nameLabel)
        add(vendor)
      }, BorderLayout.CENTER)
      add(thumbnails, BorderLayout.EAST)
    }
    val button = object : JToggleButton() {
      override fun getToolTipText(event: MouseEvent?): String? {
        if (event == null) return null
        val point = SwingUtilities.convertPoint(this, event.point, thumbnails)
        val label = thumbnails.getComponentAt(point) as? JBLabel
        return if (label?.icon == null) null else super.getToolTipText(event)
      }
    }.apply {
      isContentAreaFilled = false
      isFocusPainted = false
      isRolloverEnabled = true
      border = inset
      alignmentX = 0f
      alignmentY = 0f
      maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
      layout = BorderLayout()
      add(content, BorderLayout.CENTER)
    }
    val panel = SelectablePanel.wrap(button, PluginManagerConfigurable.MAIN_BG_COLOR).apply {
      selectionArc = JBUI.scale(8)
      selectionInsets = hoverInsets
      layout = object : OverlayLayout(this) {
        override fun layoutContainer(target: Container) {
          super.layoutContainer(target)
          updateGradient()
        }
      }
      add(gradientPanel)
    }
    private val focusBorder = createUnifiedPluginFocusBorder(button, inset, panel.selectionInsets, panel.selectionArc)
    private var hasKeyboardFocus = false
    private var shown: UnifiedPluginBundleItem? = null
    private var shownMembers = emptyList<PluginUiModel?>()
    private var gradientImage: BufferedImage? = null
    private var idleGradient: Icon? = null
    private var hoverGradient: Icon? = null
    private var selectedGradient: Icon? = null

    init {
      val inspectorContext = UiInspectorContextProvider { bundleUiInspectorContext(shown) }
      UiInspectorUtil.registerProvider(panel, inspectorContext)
      UiInspectorUtil.registerProvider(button, inspectorContext)
      button.addActionListener { select(id) }
      button.model.addChangeListener { renderSelection() }
      button.addFocusListener(object : FocusAdapter() {
        override fun focusGained(event: FocusEvent) {
          hasKeyboardFocus = event.cause != FocusEvent.Cause.MOUSE_EVENT
          renderSelection()
          if (event.cause == FocusEvent.Cause.TRAVERSAL && !button.isSelected) select(id)
        }

        override fun focusLost(event: FocusEvent) {
          hasKeyboardFocus = false
          renderSelection()
        }
      })
    }

    fun render(item: UnifiedPluginBundleItem, selected: Boolean, members: BundleMemberModels) {
      button.isSelected = selected
      val visibleIds = item.included.take(THUMBNAIL_LIMIT)
      val visibleMembers = visibleIds.map { members[it] }
      if (shown != item || shownMembers != visibleMembers) {
        shown = item
        shownMembers = visibleMembers
        artwork.icon = bundleIcon(item, iconSize)
        updateGradient()
        nameLabel.text = item.name
        vendor.text = if (item.installed) IdeBundle.message("plugin.bundles.vendor.installed", item.vendor) else item.vendor
        thumbnails.removeAll()
        for (id in visibleIds) thumbnails.add(JBLabel(pluginIcon(id, members[id], 16)))
        val remaining = item.included.size - visibleMembers.size
        if (remaining > 0) thumbnails.add(bundleLabel(IdeBundle.message("plugin.bundles.thumbnails.more", remaining)))
        val size = content.preferredSize
        JBInsets.addTo(size, inset.getBorderInsets(button))
        button.preferredSize = size
        button.minimumSize = Dimension(0, size.height)
        val vendorText = vendor.text
        button.accessibleContext.accessibleName = if (vendorText.isNullOrBlank()) {
          item.name
        }
        else {
          IdeBundle.message("plugin.bundles.row.accessible.name", item.name, vendorText, item.included.size)
        }
        button.toolTipText = item.included.take(THUMBNAIL_LIMIT).joinToString(", ") { members[it]?.name ?: it.idString }.ifEmpty { null }
      }
      renderSelection()
    }

    private fun updateGradient() {
      val image = shown?.artwork?.gradient
      val width = panel.width - hoverInsets.left - hoverInsets.right
      val height = panel.height - hoverInsets.top - hoverInsets.bottom
      if (image == null || width <= 0 || height <= 0) {
        gradientImage = null
        idleGradient = null
        hoverGradient = null
        selectedGradient = null
        updateGradientIcon()
        return
      }
      if (gradientImage === image && idleGradient?.let { it.iconWidth == width && it.iconHeight == height } == true) return
      gradientImage = image
      val icon = RoundedIcon(ImageUtil.scaleImage(image, width, height), panel.selectionArc.toDouble() / minOf(width, height))
      idleGradient = IconLoader.getTransparentIcon(icon, IDLE_GRADIENT_OPACITY)
      hoverGradient = IconLoader.getTransparentIcon(icon, HOVER_GRADIENT_OPACITY)
      selectedGradient = IconLoader.getTransparentIcon(icon, SELECTED_GRADIENT_OPACITY)
      updateGradientIcon()
    }

    private fun updateGradientIcon() {
      gradient.icon = when {
        button.isSelected -> selectedGradient
        button.model.isRollover -> hoverGradient
        else -> idleGradient
      }
    }

    private fun renderSelection() {
      button.border = if (hasKeyboardFocus && !button.isSelected) focusBorder else inset
      val hasGradient = shown?.artwork?.gradient != null
      val useStandardSelection = button.isSelected && !hasGradient
      panel.selectionColor = when {
        useStandardSelection -> UIUtil.getListSelectionBackground(button.hasFocus())
        !hasGradient && button.model.isRollover -> ListPluginComponent.HOVER_COLOR
        else -> null
      }
      gradientPanel.isVisible = hasGradient
      updateGradientIcon()
      nameLabel.foreground = if (useStandardSelection) UIUtil.getListSelectionForeground(button.hasFocus()) else UIUtil.getLabelForeground()
      vendor.foreground = if (button.isSelected) nameLabel.foreground else UIUtil.getContextHelpForeground()
    }
  }
}

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class UnifiedPluginBundleDetailsView @RequiresEdt constructor(
  density: UnifiedPluginsPageDensityVariant,
  private val requestAction: ((UnifiedPluginBundleItem) -> Unit)?,
  private val rowFactory: PluginRowFactory?,
  beforeRowRelease: (PluginOccurrenceId, PluginRow) -> Unit,
) : AutoCloseable {
  private val rowMetrics = UnifiedPluginRowMetrics.forCompactRows(density.compactRows)
  private val memberIconSize = (PluginLogo.height() * density.pluginIconScale).toInt()
  private val contents = JPanel(ListLayout.vertical(10, horGrow = GrowPolicy.NO_GROW)).apply {
    background = PluginManagerConfigurable.MAIN_BG_COLOR
    border = JBUI.Borders.empty(16, DETAILS_GRID_INSET)
  }
  private val scrollPane = JBScrollPane(contents).apply {
    border = CustomLineBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, JBUI.insetsTop(1))
    viewportBorder = null
    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
  }
  val component: JComponent = scrollPane
  private var viewportWidth = 0
  private var displayed: UnifiedPluginBundleItem? = null
  private var displayedMembers: BundleMemberModels? = null
  private val reconciler = rowFactory?.createReconciler(beforeRowRelease)
  private var memberRows = emptyMap<PluginId, PluginRowBinding<PluginRow>>()
  private val placeholders = HashMap<PluginId, JComponent>()
  private val iconLabel = JBLabel()
  private val titleLabel = bundleLabel().apply { font = JBFont.h3().asBold() }
  private val vendorLabel = bundleLabel().apply { foreground = UIUtil.getContextHelpForeground() }
  private val sourceLabel = bundleLabel().apply {
    font = JBFont.small()
    foreground = UIUtil.getContextHelpForeground()
    isVisible = false
  }
  private val description = object : JBTextArea() {
    override fun getPreferredSize(): Dimension {
      if (viewportWidth == 0) return super.getPreferredSize()
      val contentInsets = contents.insets
      val width = (viewportWidth - contentInsets.left - contentInsets.right).coerceAtLeast(1)
      val textInsets = insets
      val textWidth = (width - textInsets.left - textInsets.right).coerceAtLeast(1)
      val view = getUI().getRootView(this)
      view.setSize(textWidth.toFloat(), Float.MAX_VALUE)
      return Dimension(width, ceil(view.getPreferredSpan(View.Y_AXIS)).toInt() + textInsets.top + textInsets.bottom)
    }
  }.apply {
    font = UIUtil.getLabelFont()
    foreground = UIUtil.getLabelForeground()
    isOpaque = false
    isEditable = false
    isFocusable = false
    lineWrap = true
    wrapStyleWord = true
    border = JBUI.Borders.empty(0, DETAILS_TEXT_INDENT, 8, DETAILS_TEXT_INDENT)
    columns = 20
  }
  private val actionButton = JButton().apply {
    isRequestFocusEnabled = false
    addActionListener { displayed?.let { requestAction?.invoke(it) } }
  }
  private val actionStatus = bundleLabel().apply { foreground = UIUtil.getContextHelpForeground() }
  private val included = MemberGroup(IdeBundle.message("plugin.bundles.details.included.accessible.name"))
  private val noIncludedPlugins = bundleLabel(IdeBundle.message("plugin.bundles.details.empty")).apply {
    border = JBUI.Borders.empty(0, DETAILS_TEXT_INDENT)
    isVisible = false
  }
  private val recommendedTitle = IdeBundle.message("plugin.bundles.details.recommended")
  private val recommendedHeader = JPanel(ListLayout.vertical(ROW_GAP)).apply {
    isOpaque = false
    isVisible = false
    border = JBUI.Borders.compound(
      JBUI.Borders.empty(8, DETAILS_TEXT_INDENT, 4, DETAILS_TEXT_INDENT),
      CustomLineBorder(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR, JBUI.insetsTop(1)),
      JBUI.Borders.emptyTop(14),
    )
    add(bundleLabel(recommendedTitle).apply { font = JBFont.label().asBold() })
    add(bundleLabel(IdeBundle.message("plugin.bundles.details.recommended.install.separately")).apply {
      foreground = UIUtil.getContextHelpForeground()
    })
  }
  private val recommended = MemberGroup(recommendedTitle)

  init {
    contents.add(JPanel(HorizontalLayout(JBUI.scale(10))).apply {
      isOpaque = false
      border = JBUI.Borders.empty(0, DETAILS_TEXT_INDENT)
      add(iconLabel)
      add(JPanel(ListLayout.vertical(0)).apply {
        isOpaque = false
        add(titleLabel)
        add(vendorLabel)
        add(sourceLabel)
      })
    }, GrowPolicy.GROW)
    contents.add(description, GrowPolicy.GROW)
    if (requestAction != null) {
      contents.add(JPanel(HorizontalLayout(12)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, DETAILS_TEXT_INDENT)
        add(actionButton)
        add(actionStatus)
      }, GrowPolicy.GROW)
    }
    contents.add(included.component)
    contents.add(noIncludedPlugins)
    contents.add(recommendedHeader, GrowPolicy.GROW)
    contents.add(recommended.component)
    scrollPane.viewport.addChangeListener {
      val width = scrollPane.viewport.extentSize.width
      if (viewportWidth != width) {
        viewportWidth = width
        description.revalidate()
        included.component.revalidate()
        recommended.component.revalidate()
      }
    }
  }

  @RequiresEdt
  fun render(item: UnifiedPluginBundleItem, members: BundleMemberModels, actionState: PluginBundleActionState) {
    val includedIds = item.included
    actionButton.text = IdeBundle.message(if (item.installed) "plugin.bundles.uninstall.action" else "plugin.bundles.install.action")
    actionButton.isEnabled = actionState == PluginBundleActionState.READY
    actionStatus.text = when (actionState) {
      PluginBundleActionState.READY -> {
        val installed = includedIds.count { id -> members.installationStates[id]?.fullyInstalled ?: (id in members.installed) }
        if (includedIds.isEmpty()) "" else IdeBundle.message("plugin.bundles.details.installed.count", installed, includedIds.size)
      }
      PluginBundleActionState.WORKING -> IdeBundle.message("plugin.bundles.operation.working")
      PluginBundleActionState.INSTALL_PENDING -> IdeBundle.message("plugin.bundles.install.pending")
      PluginBundleActionState.UNINSTALL_PENDING -> IdeBundle.message("plugin.bundles.uninstall.pending")
    }
    actionStatus.isVisible = actionStatus.text.isNotEmpty()
    if (displayed == item && displayedMembers == members) return
    if (displayed?.id != item.id) placeholders.clear()
    if (displayed != item) {
      iconLabel.icon = bundleIcon(item, 40)
      titleLabel.text = IdeBundle.message("plugin.bundles.details.title", item.name)
      vendorLabel.text = item.vendor
      val repositoryUrl = item.repositoryUrl
      sourceLabel.text = repositoryUrl?.let { IdeBundle.message("plugin.bundles.details.source", shortenPluginSourceNameForLabel(it)) }
      sourceLabel.toolTipText = repositoryUrl
      sourceLabel.isVisible = repositoryUrl != null
      description.text = when {
        item.descriptorFailed -> IdeBundle.message("plugin.bundles.details.failed")
        item.descriptor == null -> IdeBundle.message("plugin.bundles.details.loading")
        else -> item.descriptor.description
      }
      description.isVisible = description.text.isNotBlank()
      component.accessibleContext.accessibleName = titleLabel.text
    }
    displayed = item
    displayedMembers = members
    val recommendedIds = item.recommended
    val bindings = reconcileRows(includedIds + recommendedIds, members)
    memberRows = bindings.associateBy { it.item.pluginId }
    included.render(includedIds)
    noIncludedPlugins.isVisible = includedIds.isEmpty()
    recommendedHeader.isVisible = recommendedIds.isNotEmpty()
    recommended.render(recommendedIds)
    rowFactory?.rowsRendered(bindings)
    included.component.revalidate()
    recommended.component.revalidate()
    contents.revalidate()
    contents.repaint()
  }

  @RequiresEdt
  fun memberSelection(id: PluginId): PluginDetailsSelection? =
    memberRows[id]?.let { PluginDetailsSelection(it.occurrenceId, it.row) }

  private fun reconcileRows(ids: List<PluginId>, members: BundleMemberModels): List<PluginRowBinding<PluginRow>> {
    val factory = rowFactory ?: return emptyList()
    val items = ids.mapNotNull(members.rows::get)
    val sections = items.groupBy { item ->
      val model = checkNotNull(item.modelHandle).model
      when {
        item.pluginId in members.installed -> if (model.isBundled) PluginSectionId.Bundled else PluginSectionId.Installed
        model.repositoryName != null -> PluginSectionId.CustomRepository(checkNotNull(model.repositoryName))
        else -> PluginSectionId.Marketplace
      }
    }.mapValues { (id, items) -> PluginSectionState(id, items = items) }
    val sectionsByPluginId = buildMap {
      for (section in sections.values) {
        for (item in section.items) put(item.pluginId, section)
      }
    }
    val specifications = items.map { item -> factory.specification(sectionsByPluginId.getValue(item.pluginId), item) }
    return checkNotNull(reconciler).reconcile(specifications)
  }

  override fun close() {
    if (displayed == null) return
    displayed = null
    displayedMembers = null
    memberRows = emptyMap()
    reconciler?.close()
    rowFactory?.rowsRendered(emptyList())
    placeholders.clear()
    included.clear()
    recommended.clear()
  }

  private inner class MemberGroup(@Nls groupName: String) {
    val component = JPanel(BundleMemberGridLayout(
      availableWidth = {
        if (viewportWidth == 0) return@BundleMemberGridLayout JBUI.scale(MAX_MEMBER_WIDTH)
        val contentInsets = contents.insets
        (viewportWidth - contentInsets.left - contentInsets.right).coerceAtLeast(0)
      },
      largestGroupSize = { displayed?.let { maxOf(it.included.size, it.recommended.size) } ?: 0 },
    )).apply {
      isOpaque = false
      isVisible = false
      getAccessibleContext().accessibleName = groupName
    }

    fun render(ids: List<PluginId>) {
      component.isVisible = ids.isNotEmpty()
      val components = ids.map { id ->
        memberRows[id]?.row?.component ?: placeholders.getOrPut(id) {
          JPanel(BorderLayout(JBUI.scale(rowMetrics.iconGap), 0)).apply {
            isOpaque = false
            border = rowMetrics.contentBorder(outerHorizontalInset = 0)
            val icon = pluginIcon(id, null, memberIconSize)
            add(JBLabel(icon).apply {
              verticalAlignment = SwingConstants.TOP
              preferredSize = Dimension(icon.iconWidth, maxOf(icon.iconHeight, JBUI.scale(rowMetrics.coreHeight)))
            }, BorderLayout.LINE_START)
            add(bundleLabel(id.idString).apply { verticalAlignment = SwingConstants.TOP }, BorderLayout.CENTER)
            add(bundleLabel(IdeBundle.message("plugin.bundles.member.not.installed")).apply {
              foreground = UIUtil.getContextHelpForeground()
            }, BorderLayout.LINE_END)
          }
        }
      }
      for (child in component.components) {
        if (child !in components) component.remove(child)
      }
      components.forEachIndexed { index, child ->
        if (child.parent !== component) component.add(child, index)
        else if (component.getComponentZOrder(child) != index) component.setComponentZOrder(child, index)
      }
    }

    fun clear() {
      component.removeAll()
      component.isVisible = false
    }
  }
}

private class BundleMemberGridLayout(
  private val availableWidth: () -> Int,
  private val largestGroupSize: () -> Int,
) : LayoutManager {
  override fun addLayoutComponent(name: String?, component: Component) = Unit

  override fun removeLayoutComponent(component: Component) = Unit

  override fun preferredLayoutSize(target: Container): Dimension = layoutGrid(target, placeComponents = false)

  override fun minimumLayoutSize(target: Container): Dimension = preferredLayoutSize(target).apply { width = 0 }

  override fun layoutContainer(target: Container) {
    layoutGrid(target, placeComponents = true)
  }

  private fun layoutGrid(target: Container, placeComponents: Boolean): Dimension {
    val cells = target.components.filter { it.isVisible }
    if (cells.isEmpty()) return Dimension()

    val gap = JBUI.scale(ROW_GAP)
    val width = availableWidth()
    val columnLimit = maxOf(cells.size, largestGroupSize())
    val columns = ((width + gap) / (JBUI.scale(MIN_MEMBER_COLUMN_WIDTH) + gap)).coerceIn(1, columnLimit)
    val cellWidth = ((width - gap * (columns - 1)) / columns).coerceAtMost(JBUI.scale(MAX_MEMBER_WIDTH))
    val leftToRight = target.componentOrientation.isLeftToRight
    var y = 0
    for (row in cells.chunked(columns)) {
      var rowHeight = 0
      row.forEachIndexed { column, component ->
        val cardHeight = component.preferredSize.height
        rowHeight = maxOf(rowHeight, cardHeight)
        if (placeComponents) {
          val offset = column * (cellWidth + gap)
          val x = if (leftToRight) offset else target.width - cellWidth - offset
          component.setBounds(x, y, cellWidth, cardHeight)
        }
      }
      y += rowHeight + gap
    }
    val usedColumns = minOf(columns, cells.size)
    return Dimension(usedColumns * (cellWidth + gap) - gap, y - gap)
  }
}

private fun bundleLabel(@Nls text: String? = null): JBLabel = JBLabel().apply {
  putClientProperty("html.disable", true)
  this.text = text
}

private fun bundleUiInspectorContext(item: UnifiedPluginBundleItem?): List<PropertyBean> {
  if (item == null) return emptyList()
  val range = item.descriptor?.buildRange ?: item.repositoryEntry?.buildRange
  return listOfNotNull(
    PropertyBean("Bundle ID", item.id.value, true),
    PropertyBean("Bundle Version", item.descriptor?.version ?: item.repositoryEntry?.version, true),
    PropertyBean("Bundle Vendor", item.vendor, true),
    PropertyBean("Bundle Source", if (item.isMarketplace) "Marketplace" else item.repositoryUrl, true),
    PropertyBean("Bundle Installed", item.installed, true),
    range?.let { PropertyBean("Bundle Build Range", "${it.since ?: "*"}..${it.until ?: "*"}", true) },
    item.replaces?.let { PropertyBean("Bundle Replaces", it, true) },
    PropertyBean("Bundle Included Plugins", item.included.joinToString(", ") { it.idString }, true),
    PropertyBean("Bundle Recommended Plugins", item.recommended.joinToString(", ") { it.idString }, true),
    PropertyBean("Bundle Descriptor Failed", item.descriptorFailed, true).takeIf { item.descriptorFailed },
  )
}

private fun bundleIcon(item: UnifiedPluginBundleItem, size: Int): Icon =
  (item.artwork?.icon?.let(::ImageIcon) ?: AllIcons.Plugins.PluginLogo).let { icon ->
    IconUtil.scale(icon, null, JBUI.scale(size).toFloat() / maxOf(icon.iconHeight, icon.iconWidth, 1))
  }

private fun pluginIcon(id: PluginId, model: PluginUiModel?, size: Int): Icon =
  PluginLogo.getIcon(model?.getDescriptor() ?: PluginNode(id), false, false, false).fitHeight(size)

private fun Icon.fitHeight(size: Int): Icon = IconUtil.scale(this, null, JBUI.scale(size).toFloat() / iconHeight.coerceAtLeast(1))

private const val THUMBNAIL_LIMIT = 3
private const val IDLE_GRADIENT_OPACITY = 32f / 255f
private const val HOVER_GRADIENT_OPACITY = 48f / 255f
private const val SELECTED_GRADIENT_OPACITY = 64f / 255f
private const val DETAILS_GRID_INSET = 8
private const val DETAILS_TEXT_INDENT = 8
private const val MIN_MEMBER_COLUMN_WIDTH = 252
private const val MAX_MEMBER_WIDTH = 360
