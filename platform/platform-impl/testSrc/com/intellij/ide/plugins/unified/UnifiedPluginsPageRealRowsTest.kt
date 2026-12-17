// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleDescriptorReader
import com.intellij.ide.plugins.UnifiedPluginBundleItem
import com.intellij.ide.plugins.UnifiedPluginsPageDensityVariant
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.ide.plugins.newui.UnifiedPluginRowMetrics
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.UI
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ui.Splitter
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.awt.Component
import java.awt.Container
import java.awt.DefaultKeyboardFocusManager
import java.awt.Dimension
import java.awt.Font
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.accessibility.AccessibleRole
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

@TestApplication
@Timeout(30)
internal class UnifiedPluginsPageRealRowsTest {
  companion object {
    private const val ANCHOR_OFFSET = 8
    private const val ROW_HEIGHT = 36

    @JvmStatic
    @BeforeAll
    fun beforeAll() {
      LafManager.getInstance()
    }
  }

  @Test
  fun `bundle plugin tooltip appears only over the thumbnails`(): Unit = timeoutRunBlocking {
    val bundle = UnifiedPluginBundleItem(descriptor = PluginBundleDescriptorReader.read("""
      {
        "id": "go", "name": "Go", "vendor": "Team", "version": "1.0", "description": "",
        "included": ["one", "two", "three", "four"]
      }
    """.trimIndent().byteInputStream()))
    withContext(Dispatchers.UI) {
      val section = UnifiedPluginBundleSectionView(UnifiedPluginsPageDensityVariant.Icons32, {}, {})
      section.render(listOf(bundle), null, BundleMemberModels())
      section.component.setSize(JBUI.scale(360), section.component.preferredSize.height)
      layoutRecursively(section.component)
      val row = section.focusRow(bundle.id) as JToggleButton
      val labels = UIUtil.uiTraverser(row).filter(JBLabel::class.java).toList()
      val remaining = labels.single { it.text == "+1" }
      val thumbnails = labels.filter { it.parent === remaining.parent && it.icon != null }
      assertThat(thumbnails).hasSize(3)

      fun tooltipAt(component: Component): String? {
        val point = SwingUtilities.convertPoint(component, component.width / 2, component.height / 2, row)
        val event = MouseEvent(row, MouseEvent.MOUSE_MOVED, 0, 0, point.x, point.y, 0, false)
        return row.getToolTipText(event)
      }

      assertThat(thumbnails.map(::tooltipAt)).containsOnly("one, two, three")
      assertThat(tooltipAt(remaining)).isNull()
      assertThat(tooltipAt(labels.single { it.text == "Go" })).isNull()
      assertThat(tooltipAt(labels.single { it.icon != null && it !in thumbnails })).isNull()
    }
  }

  @Test
  fun `bundle description wraps to the pane width`(): Unit = timeoutRunBlocking {
    data class Layout(val lastLineY: Double, val remainingHeight: Double, val gapBeforeIncluded: Double)

    val bundle = UnifiedPluginBundleItem(descriptor = PluginBundleDescriptorReader.read("""
      {
        "id": "go", "name": "Go", "vendor": "Team", "version": "1.0",
        "description": "Use this bundle to develop, test, and debug Go applications. It includes support for the Go language and its tools."
      }
    """.trimIndent().byteInputStream()))
    val layouts = withContext(Dispatchers.UI) {
      UnifiedPluginBundleDetailsView(UnifiedPluginsPageDensityVariant.Baseline, null, null) { _, _ -> }.use { view ->
        view.render(bundle, BundleMemberModels(), PluginBundleActionState.READY)
        val description = UIUtil.uiTraverser(view.component).filter(JTextArea::class.java).toList().single()
        val emptyMessage = componentsOfType(view.component, JBLabel::class.java)
          .single { it.text == IdeBundle.message("plugin.bundles.details.empty") }
        listOf(280, 560, 280).map { width ->
          view.component.setSize(JBUI.scale(width), JBUI.scale(180))
          layoutRecursively(view.component)
          val lastLine = checkNotNull(description.modelToView2D(description.document.length))
          Layout(lastLine.y, description.height - lastLine.maxY, emptyMessage.y - description.y - lastLine.maxY)
        }
      }
    }
    assertThat(layouts.first().lastLineY).isGreaterThan(layouts[1].lastLineY)
    assertThat(layouts.first()).isEqualTo(layouts.last())
    val gap = JBUI.scale(10) + JBUI.scale(8)
    assertThat(layouts).allSatisfy {
      assertThat(it.remainingHeight).isNotNegative()
      assertThat(it.gapBeforeIncluded).isGreaterThanOrEqualTo(gap.toDouble())
    }
  }

  @Test
  fun `bundle member grids wrap on resize and cap row widths`(): Unit = timeoutRunBlocking {
    val bundle = UnifiedPluginBundleItem(descriptor = PluginBundleDescriptorReader.read("""
      {
        "id": "go", "name": "Go", "vendor": "Team", "version": "1.0", "description": "",
        "included": ["go.one", "go.two", "go.three", "go.four"],
        "recommended": ["extra.one", "extra.two", "extra.three", "extra.four"]
      }
    """.trimIndent().byteInputStream()))
    withContext(Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val ids = bundle.included + bundle.recommended
      val members = BundleMemberModels(rows = ids.associateWith { item(it.idString) })
      UnifiedPluginBundleDetailsView(UnifiedPluginsPageDensityVariant.Baseline, {}, factory) { _, _ -> }.use { view ->
        view.render(bundle, members, PluginBundleActionState.READY)
        val groups = listOf(bundle.included, bundle.recommended).map { group ->
          group.map { id -> factory.row(PluginSectionId.Marketplace, members.rows.getValue(id)).component }
        }
        val cardWithError = factory.row(PluginSectionId.Marketplace, members.rows.getValue(bundle.included[1]))
        val normalHeight = cardWithError.component.preferredSize.height
        val errorHeight = JBUI.scale(32)
        cardWithError.setHeight(normalHeight + errorHeight)
        val scrollPane = (view.component as JBScrollPane).apply {
          verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS
          verticalScrollBar.apply {
            isOpaque = true
            preferredSize = Dimension(JBUI.scale(14), preferredSize.height)
          }
        }
        val bundleAction = componentsOfType(scrollPane, JButton::class.java)
          .single { it.text == IdeBundle.message("plugin.bundles.uninstall.action") }
        val installedCount = bundleAction.parent.components.filterIsInstance<JBLabel>().single()
        assertThat(installedCount.text).isEqualTo(IdeBundle.message("plugin.bundles.details.installed.count", 0, 4))

        val labels = componentsOfType(scrollPane, JBLabel::class.java)
        val recommendedHint = labels.single { it.text == IdeBundle.message("plugin.bundles.details.recommended.install.separately") }
        val recommendedHeader = recommendedHint.parent
        val grids = groups.map { it.first().parent as JComponent }
        val (includedGrid, recommendedGrid) = grids
        assertThat(includedGrid.accessibleContext.accessibleName)
          .isEqualTo(IdeBundle.message("plugin.bundles.details.included.accessible.name"))
        for (grid in grids) {
          assertThat(grid.parent).isSameAs(scrollPane.viewport.view)
          assertThat(grid.border).isNull()
        }
        val defaultDetailsWidth = 549
        val widthsAndColumns = listOf(280 to 1, 480 to 1, defaultDetailsWidth to 2, 880 to 3, 1560 to 4, 280 to 1)
        for ((width, columns) in widthsAndColumns) {
          scrollPane.setSize(JBUI.scale(width), JBUI.scale(160))
          layoutRecursively(scrollPane)
          assertThat(scrollPane.viewport.extentSize.width).isEqualTo(scrollPane.width - JBUI.scale(14))

          for ((group, grid) in groups.zip(grids)) {
            val first = group.first()
            assertThat(group.filter { it.y == first.y }).containsExactlyElementsOf(group.take(columns))
            assertThat(group.map { it.width }).containsOnly(first.width)
            assertThat(group.map { it.height }).containsExactlyElementsOf(group.map { it.preferredSize.height })
            val gap = JBUI.scale(UnifiedPluginsPageView.ROW_GAP)
            for ((above, below) in group.chunked(columns).zipWithNext()) {
              assertThat(below.first().x).isEqualTo(above.first().x)
              assertThat(below.first().y).isEqualTo(above.maxOf { it.y + it.height } + gap)
            }
            assertThat(first.width).isBetween(1, JBUI.scale(360))
            if (width == 480 || width == 1560) assertThat(first.width).isEqualTo(JBUI.scale(360))
            if (width == defaultDetailsWidth) assertThat(first.width).isGreaterThanOrEqualTo(JBUI.scale(252))
            for ((left, right) in group.take(columns).zipWithNext()) {
              assertThat(right.x).isGreaterThan(left.x + left.width)
            }
            assertThat(grid.x).isEqualTo(JBUI.scale(8))
            assertThat(grid.width).isEqualTo(group.maxOf { it.x + it.width })
          }
          assertThat(includedGrid.y).isGreaterThanOrEqualTo(bundleAction.parent.y + bundleAction.parent.height)
          assertThat(recommendedHeader.y).isGreaterThan(includedGrid.y + includedGrid.height)
          assertThat(recommendedGrid.y).isGreaterThan(recommendedHeader.y + recommendedHeader.height)
          assertThat(groups[0].first().width).isEqualTo(groups[1].first().width)
          val finalRow = groups.last().last()
          val finalRowBottom = SwingUtilities.convertPoint(finalRow, 0, finalRow.height, scrollPane.viewport.view).y
          assertThat(finalRowBottom).isLessThanOrEqualTo(scrollPane.viewport.view.height)
          assertThat(factory.keyboardOrder).containsExactlyElementsOf(groups.flatten())
        }
        assertThat(groups[0][0].width).isLessThan(JBUI.scale(360))
        val nextCard = groups[0][2]
        val yWithError = nextCard.y
        cardWithError.setHeight(normalHeight)
        layoutRecursively(scrollPane)
        assertThat(cardWithError.component.height).isEqualTo(normalHeight)
        assertThat(nextCard.y).isEqualTo(yWithError - errorHeight)

        val descriptor = checkNotNull(bundle.descriptor)
        val oneRecommended = descriptor.copy(recommended = descriptor.recommended.take(1))
        view.render(bundle.copy(descriptor = oneRecommended), members, PluginBundleActionState.READY)
        scrollPane.setSize(JBUI.scale(defaultDetailsWidth), JBUI.scale(160))
        layoutRecursively(scrollPane)
        val includedRow = groups[0].first()
        val recommendedRow = groups[1].first()
        assertThat(recommendedRow.width).isEqualTo(includedRow.width)
        assertThat(recommendedGrid.width).isEqualTo(recommendedRow.width)
        assertThat(recommendedGrid.width).isLessThan(includedGrid.width)

        val oneInEachGroup = oneRecommended.copy(included = descriptor.included.take(1))
        view.render(bundle.copy(descriptor = oneInEachGroup), members, PluginBundleActionState.READY)
        layoutRecursively(scrollPane)
        assertThat(recommendedRow.width).isEqualTo(JBUI.scale(360))
        assertThat(includedRow.width).isEqualTo(recommendedRow.width)

        val empty = descriptor.copy(included = emptyList(), recommended = emptyList())
        view.render(bundle.copy(descriptor = empty), members, PluginBundleActionState.READY)
        layoutRecursively(scrollPane)
        assertThat(includedGrid.isVisible).isFalse()
        assertThat(recommendedGrid.isVisible).isFalse()
        assertThat(recommendedHeader.isVisible).isFalse()
        assertThat(labels.single { it.text == IdeBundle.message("plugin.bundles.details.empty") }.isVisible).isTrue()
      }
    }
  }

  @Test
  fun `bundle entries without a plugin model use regular row spacing`(): Unit = timeoutRunBlocking {
    data class Layout(val iconLocation: Point, val iconHeight: Int, val iconGap: Int, val rowHeight: Int)

    val pluginId = "sample.plugin"
    val bundle = UnifiedPluginBundleItem(descriptor = PluginBundleDescriptorReader.read("""
      {"id":"sample","name":"Sample","vendor":"Team","version":"1.0","description":"","included":["$pluginId"]}
    """.trimIndent().byteInputStream()))
    for (density in listOf(UnifiedPluginsPageDensityVariant.Baseline, UnifiedPluginsPageDensityVariant.Icons32)) {
      val layout = withContext(Dispatchers.UI) {
        UnifiedPluginBundleDetailsView(density, null, null) { _, _ -> }.use { view ->
          view.render(bundle, BundleMemberModels(), PluginBundleActionState.READY)
          view.component.setSize(JBUI.scale(440), JBUI.scale(240))
          layoutRecursively(view.component)
          val name = UIUtil.uiTraverser(view.component).filter(JBLabel::class.java).toList().single { it.text == pluginId }
          val row = name.parent
          val icon = row.components.filterIsInstance<JBLabel>().single { it.icon != null }
          Layout(icon.location, icon.icon.iconHeight, name.x - icon.x - icon.width, row.height)
        }
      }
      val metrics = UnifiedPluginRowMetrics.forCompactRows(density.compactRows)
      val verticalInset = JBUI.scale(metrics.verticalInset)
      assertThat(layout.iconLocation).isEqualTo(Point(JBUI.scale(8), verticalInset))
      assertThat(layout.iconHeight).isEqualTo(JBUI.scale(if (density.compactRows) 32 else 40))
      assertThat(layout.iconGap).isEqualTo(JBUI.scale(metrics.iconGap))
      assertThat(layout.rowHeight).isEqualTo(2 * verticalInset + JBUI.scale(metrics.coreHeight))
    }
  }

  @Test
  fun `rows are reused by model and render key and closed once`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val firstItem = item("first.plugin")
    val secondItem = item("second.plugin")
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installed, firstItem, secondItem))
    val view = createView(factory)

    view.render(controller.state.value)
    val firstRow = factory.row(PluginSectionId.Installed, firstItem)
    val secondRow = factory.row(PluginSectionId.Installed, secondItem)
    val rowsPanel = checkNotNull(firstRow.component.parent)
    assertThat(firstRow.selected).isTrue()
    assertThat(firstRow.component.parent).isNotNull()

    controller.updateSection(
      section(
        PluginSectionId.Installed,
        firstItem.copy(contentRevision = 1),
        secondItem.copy(contentRevision = 1),
      )
    )
    view.render(controller.state.value)
    assertThat(factory.row(PluginSectionId.Installed, firstItem)).isSameAs(firstRow)
    assertThat(factory.row(PluginSectionId.Installed, secondItem)).isSameAs(secondRow)

    controller.replaceSourceState(
      query = PluginsQueryState("reordered", "reordered", revision = 1),
      updatedSections = listOf(section(PluginSectionId.Installed, secondItem, firstItem)),
      mayEstablishSelection = false,
    )
    view.render(controller.state.value)

    assertThat(factory.row(PluginSectionId.Installed, firstItem)).isSameAs(firstRow)
    assertThat(factory.row(PluginSectionId.Installed, secondItem)).isSameAs(secondRow)
    assertThat(rowsPanel.components).containsExactly(secondRow.component, firstRow.component)

    val renamedFirstItem = firstItem.copy(name = "Renamed")
    controller.updateSection(section(PluginSectionId.Installed, renamedFirstItem))
    view.render(controller.state.value)
    val replacement = factory.row(PluginSectionId.Installed, renamedFirstItem)

    assertThat(replacement).isNotSameAs(firstRow)
    assertThat(firstRow.closeCount).isEqualTo(1)
    assertThat(secondRow.closeCount).isEqualTo(1)
    assertThat(firstRow.component.parent).isNull()
    assertThat(secondRow.component.parent).isNull()
    assertThat(replacement.component.parent).isNotNull()
    assertThat(rowsPanel.components).containsExactly(replacement.component)

    view.close()
    view.close()
    assertThat(replacement.closeCount).isEqualTo(1)
    assertThat(factory.renderedOccurrences).isEmpty()
  }

  @Test
  fun `section expansion keeps details for retained selection`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val items = (1..5).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(listOf(section(PluginSectionId.Installed, *items.toTypedArray())))
    val details = RecordingDetailsPresenter()
    val view = createView(RecordingRowFactory(), details)
    val visibleOccurrence = PluginOccurrenceId(PluginSectionId.Installed, items[1].pluginId)
    controller.selectOccurrence(visibleOccurrence)
    view.render(controller.state.value)
    val retainedRow = details.selection.single().row

    controller.setSectionExpanded(PluginSectionId.Installed, true)
    view.render(controller.state.value)
    assertThat(details.selection.single().occurrenceId).isEqualTo(visibleOccurrence)
    assertThat(details.selection.single().row).isSameAs(retainedRow)

    val hiddenOccurrence = PluginOccurrenceId(PluginSectionId.Installed, items.last().pluginId)
    controller.selectOccurrence(hiddenOccurrence)
    view.render(controller.state.value)
    controller.setSectionExpanded(PluginSectionId.Installed, false)
    view.render(controller.state.value)
    assertThat(controller.state.value.selectedOccurrences).isEmpty()
    assertThat(details.selection).isEmpty()
    view.close()
  }

  @Test
  fun `unified rows have a four pixel gap`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val firstItem = item("first.plugin")
    val secondItem = item("second.plugin")
    val controller = UnifiedPluginsPageController(
      listOf(section(PluginSectionId.Installed, firstItem, secondItem))
    )
    val view = createView(factory)

    view.render(controller.state.value)
    val firstRow = factory.row(PluginSectionId.Installed, firstItem).component
    val secondRow = factory.row(PluginSectionId.Installed, secondItem).component
    val rowsPanel = firstRow.parent as JComponent
    rowsPanel.setSize(JBUI.scale(500), rowsPanel.preferredSize.height)
    rowsPanel.doLayout()

    assertThat(secondRow.y - firstRow.y - firstRow.height).isEqualTo(JBUI.scale(4))
    view.close()
  }

  @Test
  fun `expanded sections grow and retain real row prefixes while scrolling`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..250).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installed, *items.toTypedArray()))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    assertThat(factory.activeRows).hasSize(100)
    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val initialViewHeight = scrollPane.viewport.view.height
    val firstRow = factory.activeRows.values.first().component
    val rowsTop = SwingUtilities.convertPoint(firstRow.parent, Point(), scrollPane.viewport.view).y
    scrollPane.viewport.viewPosition = Point(0, rowsTop + 120 * ROW_HEIGHT)

    assertThat(factory.activeRows).hasSize(200)
    assertThat(scrollPane.viewport.view.height).isEqualTo(initialViewHeight)
    assertThat(factory.row(PluginSectionId.Installed, item("plugin.121"))).isNotNull()

    scrollPane.viewport.viewPosition = Point(0, rowsTop + 220 * ROW_HEIGHT)
    assertThat(factory.activeRows).hasSize(250)
    assertThat(scrollPane.viewport.view.height).isEqualTo(initialViewHeight)
    scrollPane.viewport.viewPosition = Point()
    assertThat(factory.activeRows).hasSize(250)
    assertThat(factory.activeRows.keys.map(PluginOccurrenceId::pluginId)).contains(items.last().pluginId)
    view.close()
  }

  @Test
  fun `expanded sections retain their realized prefix across item revisions`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..250).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installed, *items.toTypedArray()))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val firstRow = factory.activeRows.values.first().component
    val rowsTop = SwingUtilities.convertPoint(firstRow.parent, Point(), scrollPane.viewport.view).y
    scrollPane.viewport.viewPosition = Point(0, rowsTop + 120 * ROW_HEIGHT)
    val retainedRow = factory.row(PluginSectionId.Installed, items[120])
    assertThat(factory.activeRows).hasSize(200)

    controller.updateSection(
      section(PluginSectionId.Installed, *items.map { it.copy(contentRevision = 1) }.toTypedArray())
    )
    view.render(controller.state.value)

    assertThat(factory.activeRows).hasSize(200)
    assertThat(factory.row(PluginSectionId.Installed, items[120])).isSameAs(retainedRow)
    view.close()
  }

  @Test
  fun `Bundled category headers follow expansion and query state`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = listOf(
      item("first.language", "Languages"),
      item("second.language", "Languages"),
      item("first.tool", "Tools"),
      item("second.tool", "Tools"),
    )
    val controller = UnifiedPluginsPageController(
      listOf(PluginSectionState(PluginSectionId.Bundled, items = items))
    )
    val view = createView(factory)

    view.render(controller.state.value)
    assertThat(categoryHeaders(view)).isEmpty()

    controller.setSectionExpanded(PluginSectionId.Bundled, true)
    view.render(controller.state.value)

    val headers = categoryHeaders(view)
    assertThat(headers.map { it.accessibleContext.accessibleName }).containsExactly("Languages", "Tools")
    headers.forEach { header ->
      assertThat(header.isOpaque).isFalse()
      assertThat(header.preferredSize.height).isEqualTo(JBUI.scale(40))
      assertThat(header.insets.top).isEqualTo(JBUI.scale(8))
      assertThat(header.insets.right).isEqualTo(JBUI.scale(12))
      assertThat(header.insets.bottom).isEqualTo(JBUI.scale(4))
      assertThat(header.insets.left).isEqualTo(JBUI.scale(16))
      val titleLabel = componentsOfType(header, JBLabel::class.java).single()
      assertThat(titleLabel.font.style).isEqualTo(Font.BOLD)
      assertThat(titleLabel.foreground).isEqualTo(UIUtil.getContextHelpForeground())
    }
    assertThat(headers.map { updatedText(categoryAction(it)) })
      .containsOnly(IdeBundle.message("plugins.configurable.enable.all"))
    assertThat(headers).allSatisfy { header ->
      val button = componentsOfType(header, ActionButton::class.java).single()
      assertThat(button.icon).isSameAs(AllIcons.Actions.More)
      assertThat(button.action.templatePresentation.getClientProperty(ActionUtil.HIDE_DROPDOWN_ICON)).isTrue()
      assertThat(button.accessibleContext.accessibleName).isEqualTo(IdeBundle.message("inline.actions.more.actions.text"))
      assertThat((button.action as ActionGroup).isPopup).isTrue()
      assertThat(button.isVisible).isTrue()
      assertThat(header.isFocusable).isTrue()
      assertThat(header.accessibleContext.accessibleDescription).isEqualTo(button.accessibleContext.accessibleName)
    }

    controller.setQuery(PluginsQueryState("language", "language", 1))
    view.render(controller.state.value)
    assertThat(categoryHeaders(view)).isEmpty()
    view.close()
  }

  @Test
  fun `Bundled promotion appears after its category header only while expanded`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val tool = item("first.tool", "Tools")
      val language = item("first.language", "Languages")
      val controller = UnifiedPluginsPageController(
        initialSections = listOf(PluginSectionState(PluginSectionId.Bundled, items = listOf(tool, language))),
        priorityBundledCategories = setOf("Tools"),
      )
      var creationCount = 0
      val promotionPanel = JPanel().apply { name = "Tools promotion" }
      val view = createView(
        factory = factory,
        createBundledCategoryPromotion = { category ->
          creationCount++
          promotionPanel.takeIf { category == "Tools" }
        },
      )

      view.render(controller.state.value)
      assertThat(creationCount).isZero()
      assertThat(promotionPanel.parent).isNull()

      controller.setSectionExpanded(PluginSectionId.Bundled, true)
      view.render(controller.state.value)

      val toolsHeader = categoryHeaders(view).single { it.accessibleContext.accessibleName == "Tools" }
      val toolRow = factory.row(PluginSectionId.Bundled, tool).component
      assertThat(promotionPanel.parent).isSameAs(toolsHeader.parent)
      assertThat(toolsHeader.parent.components.toList()).containsSubsequence(toolsHeader, promotionPanel, toolRow)
      assertThat(creationCount).isEqualTo(2)

      view.render(controller.state.value)
      assertThat(creationCount).isEqualTo(2)

      controller.setSectionExpanded(PluginSectionId.Bundled, false)
      view.render(controller.state.value)
      assertThat(promotionPanel.parent).isNull()

      controller.setSectionExpanded(PluginSectionId.Bundled, true)
      controller.setQuery(PluginsQueryState("tool", "tool", 1))
      view.render(controller.state.value)
      assertThat(promotionPanel.parent).isNull()
      assertThat(creationCount).isEqualTo(2)
      view.close()
    }

  @Test
  fun `Bundled category action includes unrealized rows and later categories appear while scrolling`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val languages = (1..120).map { item("language.$it", "Languages") }
      val tools = (1..30).map { item("tool.$it", "Tools") }
      val controller = UnifiedPluginsPageController(
        listOf(PluginSectionState(PluginSectionId.Bundled, items = languages + tools))
      )
      controller.setSectionExpanded(PluginSectionId.Bundled, true)
      val actions = ArrayList<BundledPluginCategoryGroupState>()
      val view = createView(factory, onBundledCategoryAction = actions::add)
      view.render(controller.state.value)
      prepareForScrolling(view)

      assertThat(factory.activeRows).hasSize(100)
      assertThat(categoryHeaders(view).map { it.accessibleContext.accessibleName }).containsExactly("Languages")
      val action = categoryAction(categoryHeaders(view).single())
      action.actionPerformed(TestActionEvent.createTestEvent(action))
      assertThat(actions.single().pluginIds).containsExactlyElementsOf(languages.map(PluginItemState::pluginId))

      val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
      val firstRow = factory.activeRows.values.first().component
      val rowsTop = SwingUtilities.convertPoint(firstRow.parent, Point(), scrollPane.viewport.view).y
      scrollPane.viewport.viewPosition = Point(0, rowsTop + 130 * ROW_HEIGHT)

      assertThat(factory.activeRows).hasSize(150)
      assertThat(categoryHeaders(view).map { it.accessibleContext.accessibleName }).containsExactly("Languages", "Tools")

      val selectedItem = tools.first()
      controller.selectOccurrence(PluginOccurrenceId(PluginSectionId.Bundled, selectedItem.pluginId))
      view.render(controller.state.value)
      assertThat(factory.row(PluginSectionId.Bundled, selectedItem).selected).isTrue()
      view.close()
    }

  @Test
  fun `suggested follows the Bundled footer after scrolling through the section`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val bundled = (1..150).map { item("bundled.$it", "Languages") }
      val suggested = item("suggested.plugin")
      val controller = UnifiedPluginsPageController(
        listOf(PluginSectionState(PluginSectionId.Bundled, items = bundled), section(PluginSectionId.Suggested, suggested))
      )
      createView(factory).use { view ->
        view.render(controller.state.value)
        prepareForScrolling(view)
        controller.setSectionExpanded(PluginSectionId.Bundled, true)
        view.render(controller.state.value)

        val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
        val sectionsPanel = scrollPane.viewport.view as JComponent
        sectionsPanel.addNotify()
        try {
          sectionsPanel.validate()
          assertThat(factory.activeRows).hasSize(101)

          val firstRow = factory.activeRows.values.first().component
          val rowsTop = SwingUtilities.convertPoint(firstRow.parent, Point(), scrollPane.viewport.view).y
          scrollPane.viewport.viewPosition = Point(0, rowsTop + 130 * ROW_HEIGHT)
          assertThat(factory.activeRows).hasSize(151)
          sectionsPanel.validate()

          val lastBundled = controller.state.value.sections.single { it.id == PluginSectionId.Bundled }.items.last()
          val bundledRow = factory.row(PluginSectionId.Bundled, lastBundled).component
          val bundledSection = bundledRow.parent.parent
          val collapseButton = componentsOfType(bundledSection, JToggleButton::class.java)
            .single { it.accessibleContext.accessibleName == IdeBundle.message("plugins.configurable.show.less") }
          val footerTop = componentOffset(scrollPane, collapseButton)
          assertThat(footerTop - componentOffset(scrollPane, bundledRow) - bundledRow.height).isEqualTo(JBUI.scale(4))
          val suggestedRow = factory.row(PluginSectionId.Suggested, suggested).component
          val suggestedSection = suggestedRow.parent.parent as JComponent
          val gap = componentOffset(scrollPane, suggestedSection) - footerTop - collapseButton.height
          assertThat(gap).isEqualTo(JBUI.scale(8))
        }
        finally {
          sectionsPanel.removeNotify()
        }
      }
    }

  @Test
  fun `render realizes the selected occurrence in an expanded section`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val details = RecordingDetailsPresenter()
    val items = (1..250).map { item("plugin.$it") }
    val selectedItem = items[174]
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installed, *items.toTypedArray()))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory, details)
    view.render(controller.state.value)
    assertThat(factory.activeRows).hasSize(100)

    val selectedOccurrence = PluginOccurrenceId(PluginSectionId.Installed, selectedItem.pluginId)
    controller.selectOccurrence(selectedOccurrence)
    view.render(controller.state.value)

    assertThat(factory.activeRows).hasSize(200)
    assertThat(factory.row(PluginSectionId.Installed, selectedItem).selected).isTrue()
    assertThat(details.selection.single().occurrenceId).isEqualTo(selectedOccurrence)
    view.close()
  }

  @Test
  fun `selection at a real row chunk boundary realizes the next keyboard target`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val items = (1..250).map { item("plugin.$it") }
      val controller = UnifiedPluginsPageController()
      controller.updateSection(section(PluginSectionId.Installed, *items.toTypedArray()))
      controller.setSectionExpanded(PluginSectionId.Installed, true)
      val view = createView(factory)
      view.render(controller.state.value)
      assertThat(factory.activeRows).hasSize(100)

      controller.selectOccurrence(PluginOccurrenceId(PluginSectionId.Installed, items[99].pluginId))
      view.render(controller.state.value)

      assertThat(factory.activeRows).hasSize(200)
      assertThat(factory.row(PluginSectionId.Installed, items[100])).isNotNull()
      view.close()
    }

  @Test
  fun `compatible multi selection renders every row and details occurrence`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val details = RecordingDetailsPresenter()
      val first = item("first.plugin")
      val second = item("second.plugin")
      val section = section(PluginSectionId.Installed, first, second)
      val controller = UnifiedPluginsPageController(listOf(section))
      val occurrences = section.items.map { section.occurrenceId(it.pluginId) }
      controller.selectOccurrences(occurrences)
      val view = createView(factory, details)

      view.render(controller.state.value)

      assertThat(factory.row(PluginSectionId.Installed, first).selected).isTrue()
      assertThat(factory.row(PluginSectionId.Installed, second).selected).isTrue()
      assertThat(details.selection.map(PluginDetailsSelection::occurrenceId)).containsExactlyElementsOf(occurrences)
      view.close()
    }

  @Test
  fun `Select All renders plugins from expanded related sections`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val details = RecordingDetailsPresenter()
      val installedItems = (1..4).map { item("installed.$it") }
      val bundledItems = (1..5).map { item("bundled.$it") }
      val controller = UnifiedPluginsPageController(listOf(
        section(PluginSectionId.Installed, *installedItems.toTypedArray()),
        section(PluginSectionId.Bundled, *bundledItems.toTypedArray()),
      ))
      val view = createView(factory, details)
      view.render(controller.state.value)
      assertThat(factory.activeRows).hasSize(PluginSectionState.COLLAPSED_ITEM_LIMIT * 2)

      val activeOccurrence = PluginOccurrenceId(PluginSectionId.Installed, installedItems.first().pluginId)
      assertThat(controller.selectAllDisplayed(activeOccurrence)).isTrue()
      view.render(controller.state.value)

      assertThat(factory.activeRows).hasSize(installedItems.size + bundledItems.size)
      assertThat(factory.activeRows.values).allMatch(RecordingRow::selected)
      assertThat(details.selection.map(PluginDetailsSelection::occurrenceId))
        .containsExactlyElementsOf(controller.state.value.selectedOccurrences)
      view.close()
    }

  @Test
  fun `Tab order uses one plugin row and arrows reach the headers`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val installedItems = (1..4).map { item("installed.$it") }
    val bundledItems = (1..4).map { item("bundled.$it", "Languages") }
    val controller = UnifiedPluginsPageController(
      listOf(
        section(PluginSectionId.Installed, *installedItems.toTypedArray()),
        section(PluginSectionId.Bundled, *bundledItems.toTypedArray()),
      ),
      priorityBundledCategories = setOf("Languages"),
    )
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    controller.setSectionExpanded(PluginSectionId.Bundled, true)
    val promotionButton = JButton("Promotion")
    val view = createView(
      factory,
      createBundledCategoryPromotion = { JPanel().apply { add(promotionButton) } },
    )
    val selectedOccurrence = PluginOccurrenceId(PluginSectionId.Installed, installedItems[1].pluginId)
    controller.selectOccurrence(selectedOccurrence)
    view.render(controller.state.value)

    val selectedRow = factory.row(PluginSectionId.Installed, installedItems[1])
    val order = view.focusTraversalOrder()
    assertThat((view.component as Splitter).firstComponent.isFocusTraversalPolicyProvider).isTrue()
    assertThat(order).containsExactly(selectedRow.component)
    val categoryHeader = categoryHeaders(view).single()
    val categoryAction = componentsOfType(categoryHeader, ActionButton::class.java).single()

    controller.selectOccurrence(PluginOccurrenceId(PluginSectionId.Bundled, bundledItems.first().pluginId))
    view.render(controller.state.value)
    val bundledRow = factory.row(PluginSectionId.Bundled, bundledItems.first())
    val bundledOrder = view.focusTraversalOrder()
    assertThat(bundledOrder).containsSubsequence(promotionButton, bundledRow.component)
    assertThat(bundledOrder).doesNotContain(categoryHeader, categoryAction, bundledRow.actionButton)
    assertThat(factory.keyboardOrder).containsSubsequence(categoryHeader, bundledRow.component)
    assertThat(factory.keyboardOrder).doesNotContain(categoryAction, promotionButton, bundledRow.actionButton)
    assertThat(factory.keyboardOrder.filterIsInstance<JToggleButton>().map { it.accessibleContext.accessibleName })
      .contains(
        "${IdeBundle.message("plugin.manager.tab.installed")}, 4, ${IdeBundle.message("plugins.configurable.show.less")}",
        "${IdeBundle.message("plugins.configurable.bundled")}, 4, ${IdeBundle.message("plugins.configurable.show.less")}",
      )

    controller.selectOccurrences(installedItems.take(2).map { PluginOccurrenceId(PluginSectionId.Installed, it.pluginId) })
    view.render(controller.state.value)
    assertThat(view.focusTraversalOrder().filter { it in factory.activeRows.values.map(RecordingRow::component) })
      .containsExactly(selectedRow.component)

    controller.selectOccurrence(null)
    view.render(controller.state.value)
    val firstRow = factory.row(PluginSectionId.Installed, installedItems.first())
    assertThat(view.focusTraversalOrder().filter { it in factory.activeRows.values.map(RecordingRow::component) })
      .containsExactly(firstRow.component)
    view.close()
  }

  @Test
  fun `arrow order includes both footer actions and expansion keeps the preview focus`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val sectionId = PluginSectionId.Installed
      val items = (1..5).map { item("installed.$it") }
      val controller = UnifiedPluginsPageController(listOf(section(sectionId, *items.toTypedArray())))
      val selected = PluginOccurrenceId(sectionId, items.first().pluginId)
      controller.selectOccurrence(selected)
      lateinit var view: UnifiedPluginsPageView
      view = createView(factory, onSectionExpansionChanged = { id, expanded ->
        controller.setSectionExpanded(id, expanded)
        view.render(controller.state.value)
      })
      view.use {
        view.render(controller.state.value)
        prepareForScrolling(view)

        val previewRows = factory.activeRows.values.toList()
        val header = factory.keyboardOrder.first() as JToggleButton
        val footer = factory.keyboardOrder.last() as JToggleButton
        assertThat(footer.accessibleContext.accessibleName).isEqualTo(IdeBundle.message("plugins.configurable.show.hidden.row", 2))
        assertThat(factory.keyboardOrder).containsExactlyElementsOf(listOf(header) + previewRows.map { it.component } + footer)

        val originalFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        val focusManager = object : DefaultKeyboardFocusManager() {
          override fun getFocusOwner(): Component = footer
        }
        KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
        try {
          val focus = FocusEvent(footer, FocusEvent.FOCUS_GAINED, false, null, FocusEvent.Cause.TRAVERSAL)
          footer.focusListeners.forEach { it.focusGained(focus) }
          val enterKey = footer.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
          footer.actionMap.get(enterKey).actionPerformed(ActionEvent(footer, ActionEvent.ACTION_PERFORMED, null))

          assertThat(footer.accessibleContext.accessibleName).isEqualTo(IdeBundle.message("plugins.configurable.show.less"))
          val expandedRows = items.map { factory.row(sectionId, it).component }
          assertThat(factory.keyboardOrder).containsExactlyElementsOf(listOf(header) + expandedRows + footer)
          assertThat(previewRows.last().lastFocusCause).isEqualTo(FocusEvent.Cause.TRAVERSAL)
          assertThat(controller.state.value.selectedOccurrences).containsExactly(selected)

          footer.actionMap.get(enterKey).actionPerformed(ActionEvent(footer, ActionEvent.ACTION_PERFORMED, null))
          assertThat(factory.keyboardOrder).containsExactlyElementsOf(listOf(header) + previewRows.map { it.component } + footer)
          assertThat(controller.state.value.selectedOccurrences).containsExactly(selected)
        }
        finally {
          KeyboardFocusManager.setCurrentKeyboardFocusManager(originalFocusManager)
        }
      }
    }

  @Test
  fun `Marketplace link follows Suggested rows in arrow order and stays outside Tab order`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val first = item("suggested.first")
      val last = item("suggested.last")
      val repositoryId = PluginSectionId.CustomRepository("repository")
      val repositoryItem = item("repository.plugin")
      val controller = UnifiedPluginsPageController(listOf(
        section(PluginSectionId.Suggested, first, last),
        section(PluginSectionId.Marketplace, item("marketplace.plugin")),
        section(repositoryId, repositoryItem),
      ))

      createView(factory).use { view ->
        view.render(controller.state.value, showMarketplaceLink = true)
        prepareForScrolling(view)

        val link = componentsOfType(view.component, ActionLink::class.java).single()
        val firstRow = factory.row(PluginSectionId.Suggested, first)
        val lastRow = factory.row(PluginSectionId.Suggested, last).component
        val linkTop = SwingUtilities.convertPoint(link, Point(), view.component).y
        val lastRowBottom = SwingUtilities.convertPoint(lastRow, Point(0, lastRow.height), view.component).y
        assertThat(linkTop - lastRowBottom).isEqualTo(JBUI.scale(4))
        assertThat(link.accessibleContext.accessibleName).isEqualTo(IdeBundle.message("plugins.configurable.more.on.marketplace"))
        assertThat(link.accessibleContext.accessibleRole).isEqualTo(AccessibleRole.HYPERLINK)
        assertThat(link.icon).isSameAs(AllIcons.Ide.External_link_arrow)
        val repositoryRow = factory.row(repositoryId, repositoryItem)
        assertThat(factory.keyboardOrder).containsExactly(firstRow.component, lastRow, link, repositoryRow.component)
        assertThat(view.focusTraversalOrder()).containsExactly(firstRow.component)

        controller.setQuery(PluginsQueryState("plugin", "plugin", revision = 1))
        view.render(controller.state.value, showMarketplaceLink = true)

        assertThat(componentsOfType(view.component, ActionLink::class.java)).isEmpty()
        assertThat(factory.keyboardOrder).doesNotContain(link)
      }
    }

  @Test
  fun `Marketplace link requires all Suggested results to be visible and loaded`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val suggestedId = PluginSectionId.Suggested
    val ready = section(suggestedId, *(1..5).map { item("suggested.$it") }.toTypedArray())
    val loading = PluginSectionStatus.Loading(showingStaleContent = false)
    val controller = UnifiedPluginsPageController(listOf(ready.copy(items = emptyList(), status = loading)))

    createView(factory).use { view ->
      fun assertLinkVisible(visible: Boolean) {
        view.render(controller.state.value, showMarketplaceLink = true)
        val text = IdeBundle.message("plugins.configurable.more.on.marketplace")
        val link = componentsOfType(view.component, ActionLink::class.java).single { it.text == text }
        assertThat(link.parent.isVisible).isEqualTo(visible)
        assertThat(link in factory.keyboardOrder).isEqualTo(visible)
        assertThat(componentsOfType(view.component, JToggleButton::class.java)).noneMatch {
          it.parent.isVisible && it.accessibleContext.accessibleName == IdeBundle.message("plugins.configurable.show.less")
        }
      }

      assertLinkVisible(false)

      controller.updateSection(ready)
      assertLinkVisible(true)

      controller.setSectionExpanded(suggestedId, false)
      assertLinkVisible(false)
      assertThat(componentsOfType(view.component, JToggleButton::class.java)).anyMatch {
        it.parent.isVisible && it.accessibleContext.accessibleName == IdeBundle.message("plugins.configurable.show.hidden.row", 2)
      }

      val collapsedItems = ready.items.take(PluginSectionState.COLLAPSED_ITEM_LIMIT)
      controller.updateSection(ready.copy(items = collapsedItems))
      assertThat(controller.state.value.sections.single { it.id == suggestedId }.expanded).isFalse()
      assertLinkVisible(true)

      controller.updateSection(ready)
      assertLinkVisible(false)
      controller.setSectionExpanded(suggestedId, true)
      assertLinkVisible(true)

      controller.updateSection(ready.copy(status = PluginSectionStatus.Loading(showingStaleContent = true)))
      assertLinkVisible(false)

      val error = PluginSectionError("Unable to load Suggested", retryable = true)
      controller.updateSection(ready.copy(status = PluginSectionStatus.Degraded(error)))
      assertLinkVisible(false)
      controller.updateSection(ready.copy(items = emptyList(), status = PluginSectionStatus.Failed(error)))
      assertLinkVisible(false)

      controller.updateSection(ready)
      assertLinkVisible(true)
    }
  }

  @Test
  fun `inserting a real-row section preserves visible occurrence offset`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val installedItems = (1..20).map { item("installed.$it") }
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installed, *installedItems.toTypedArray()))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val anchorItem = installedItems[9]
    val anchor = factory.row(PluginSectionId.Installed, anchorItem).component
    scrollToComponent(scrollPane, anchor)
    val initialOffset = componentOffset(scrollPane, anchor)

    controller.updateSection(section(PluginSectionId.Installing, *(1..4).map { item("installing.$it") }.toTypedArray()))
    view.render(controller.state.value)

    assertThat(factory.row(PluginSectionId.Installed, anchorItem).component).isSameAs(anchor)
    assertThat(componentOffset(scrollPane, anchor)).isEqualTo(initialOffset)
    view.close()
  }

  @Test
  fun `installing row height change preserves a later visible occurrence`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val installingItem = item("installing.plugin")
    val installedItems = (1..20).map { item("installed.$it") }
    val controller = UnifiedPluginsPageController()
    controller.updateSections(
      listOf(
        section(PluginSectionId.Installing, installingItem),
        section(PluginSectionId.Installed, *installedItems.toTypedArray()),
      )
    )
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val anchor = factory.row(PluginSectionId.Installed, installedItems[9]).component
    scrollToComponent(scrollPane, anchor)
    val initialOffset = componentOffset(scrollPane, anchor)
    val initialViewY = scrollPane.viewport.viewPosition.y
    val installingRow = factory.row(PluginSectionId.Installing, installingItem)

    installingRow.setHeight(ROW_HEIGHT * 3)
    controller.updateSection(section(PluginSectionId.Installing, installingItem.copy(contentRevision = 1)))
    view.render(controller.state.value)

    assertThat(factory.row(PluginSectionId.Installing, installingItem)).isSameAs(installingRow)
    assertThat(componentOffset(scrollPane, anchor)).isEqualTo(initialOffset)
    assertThat(scrollPane.viewport.viewPosition.y).isGreaterThan(initialViewY)
    view.close()
  }

  @Test
  fun `reordered real rows preserve the top visible occurrence after a height change`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val items = (1..20).map { item("installed.$it") }
      val controller = UnifiedPluginsPageController()
      controller.updateSection(section(PluginSectionId.Installed, *items.toTypedArray()))
      controller.setSectionExpanded(PluginSectionId.Installed, true)
      val view = createView(factory)
      view.render(controller.state.value)
      prepareForScrolling(view)

      val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
      scrollToComponent(scrollPane, factory.row(PluginSectionId.Installed, items[9]).component)

      val reversedItems = items.reversed()
      controller.replaceSourceState(
        query = PluginsQueryState("reordered", "reordered", revision = 1),
        updatedSections = listOf(section(PluginSectionId.Installed, *reversedItems.toTypedArray())),
        mayEstablishSelection = false,
      )
      view.render(controller.state.value)
      val visibleItems = reversedItems.filter { item ->
        val component = factory.row(PluginSectionId.Installed, item).component
        val bounds = SwingUtilities.convertRectangle(
          component,
          Rectangle(0, 0, component.width, component.height),
          scrollPane.viewport.view,
        )
        bounds.intersects(scrollPane.viewport.viewRect)
      }
      assertThat(visibleItems).hasSizeGreaterThan(2)
      val anchorItem = visibleItems.first()
      val anchor = factory.row(PluginSectionId.Installed, anchorItem).component
      val initialOffset = componentOffset(scrollPane, anchor)

      val resizedItem = visibleItems[visibleItems.size / 2]
      factory.row(PluginSectionId.Installed, resizedItem).setHeight(ROW_HEIGHT * 3)
      val revisedItems = reversedItems.map { item ->
        if (item.pluginId == resizedItem.pluginId) item.copy(contentRevision = 1) else item
      }
      controller.updateSection(section(PluginSectionId.Installed, *revisedItems.toTypedArray()))
      view.render(controller.state.value)

      assertThat(componentOffset(scrollPane, anchor)).isEqualTo(initialOffset)
      view.close()
    }

  @Test
  fun `same query refreshes preserve real-row order and visible offset`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..20).map { item("installed.$it") }
    val controller = UnifiedPluginsPageController(
      initialSections = listOf(section(PluginSectionId.Installed, *items.toTypedArray())),
    )
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    scrollToComponent(scrollPane, factory.row(PluginSectionId.Installed, items[9]).component)
    val expectedOrder = items.map { PluginOccurrenceId(PluginSectionId.Installed, it.pluginId) }
    val sourceOrders = listOf(
      items.reversed(),
      items.drop(5) + items.take(5),
      items.filterIndexed { index, _ -> index % 2 == 0 } + items.filterIndexed { index, _ -> index % 2 != 0 },
    )
    val heightChanges = listOf(items[7] to ROW_HEIGHT * 3, items[8] to ROW_HEIGHT * 2, items[7] to ROW_HEIGHT)

    sourceOrders.zip(heightChanges).forEachIndexed { index, (sourceOrder, heightChange) ->
      val viewRect = scrollPane.viewport.viewRect
      val anchor = items.asSequence()
        .map { item -> factory.row(PluginSectionId.Installed, item).component }
        .map { component ->
          component to SwingUtilities.convertRectangle(
            component,
            Rectangle(0, 0, component.width, component.height),
            scrollPane.viewport.view,
          )
        }
        .filter { (_, bounds) -> bounds.intersects(viewRect) }
        .minBy { (_, bounds) -> bounds.y }
        .first
      val anchorOffset = componentOffset(scrollPane, anchor)
      val (resizedItem, height) = heightChange
      factory.row(PluginSectionId.Installed, resizedItem).setHeight(height)
      val updatedItems = sourceOrder.map { item ->
        if (item.pluginId == resizedItem.pluginId) item.copy(contentRevision = index + 1L) else item
      }
      controller.replaceSourceState(
        query = PluginsQueryState(),
        updatedSections = listOf(section(PluginSectionId.Installed, *updatedItems.toTypedArray())),
        mayEstablishSelection = false,
      )
      view.render(controller.state.value)

      assertThat(factory.renderedOccurrences).containsExactlyElementsOf(expectedOrder)
      assertThat(componentOffset(scrollPane, anchor)).isEqualTo(anchorOffset)
    }
    view.close()
  }

  @Test
  fun `source refresh reveals a replaced selected row below the sticky header`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..20).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(listOf(section(PluginSectionId.Installed, *items.toTypedArray())))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val selectedItem = items[9]
    controller.selectOccurrence(PluginOccurrenceId(PluginSectionId.Installed, selectedItem.pluginId))
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val previousRow = factory.row(PluginSectionId.Installed, selectedItem)
    scrollToComponent(scrollPane, previousRow.component)
    val refreshedItems = items.map { item ->
      if (item.pluginId == selectedItem.pluginId) item.copy(name = "Updated plugin") else item
    }
    controller.updateSection(section(PluginSectionId.Installed, *refreshedItems.toTypedArray()))
    view.render(controller.state.value)

    val selectedRow = factory.row(PluginSectionId.Installed, selectedItem)
    assertThat(selectedRow).isNotSameAs(previousRow)
    assertThat(selectedRow.selected).isTrue()
    assertRowVisibleBelowStickyHeader(scrollPane, selectedRow.component)
    view.close()
  }

  @Test
  fun `source refresh does not reveal a replaced offscreen selected row`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..20).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(listOf(section(PluginSectionId.Installed, *items.toTypedArray())))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    scrollToComponent(scrollPane, factory.row(PluginSectionId.Installed, items[9]).component)
    val position = scrollPane.viewport.viewPosition
    val refreshedItems = listOf(items.first().copy(name = "Updated plugin")) + items.drop(1)
    controller.updateSection(section(PluginSectionId.Installed, *refreshedItems.toTypedArray()))
    view.render(controller.state.value)

    assertThat(factory.row(PluginSectionId.Installed, items.first()).selected).isTrue()
    assertThat(scrollPane.viewport.viewPosition).isEqualTo(position)
    view.close()
  }

  @Test
  fun `explicit reveal scrolls a selected row below the sticky header`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..20).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(listOf(section(PluginSectionId.Installed, *items.toTypedArray())))
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val selectedItem = items.last()
    assertThat(controller.selectAndRevealOccurrence(PluginOccurrenceId(PluginSectionId.Installed, selectedItem.pluginId))).isTrue()
    view.render(controller.state.value, revealSelection = true)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val selectedRow = factory.row(PluginSectionId.Installed, selectedItem)
    assertThat(scrollPane.viewport.viewPosition.y).isPositive()
    assertRowVisibleBelowStickyHeader(scrollPane, selectedRow.component)
    view.close()
  }

  @Test
  fun `new query reveals its default selection after the previous anchor disappears`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val factory = RecordingRowFactory()
      val initialItems = (1..20).map { item("initial.$it") }
      val controller = UnifiedPluginsPageController(
        initialSections = listOf(section(PluginSectionId.Installed, *initialItems.toTypedArray())),
      )
      controller.setSectionExpanded(PluginSectionId.Installed, true)
      val view = createView(factory)
      view.render(controller.state.value)
      prepareForScrolling(view)

      val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
      scrollToComponent(scrollPane, factory.row(PluginSectionId.Installed, initialItems[9]).component)
      val query = PluginsQueryState("replacement", "replacement", revision = 1)
      controller.setQuery(query)
      view.render(controller.state.value)

      val resultItems = (1..20).map { item("result.$it") }
      controller.replaceSourceState(
        query = query,
        updatedSections = listOf(section(PluginSectionId.Installed, *resultItems.toTypedArray())),
        mayEstablishSelection = true,
      )
      view.render(controller.state.value)

      val selectedRow = factory.row(PluginSectionId.Installed, resultItems.first())
      assertThat(selectedRow.selected).isTrue()
      assertRowVisibleBelowStickyHeader(scrollPane, selectedRow.component)
      view.close()
    }

  @Test
  fun `new query moves its selected anchor below the sticky header`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val initialItems = (1..20).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(
      initialSections = listOf(section(PluginSectionId.Installed, *initialItems.toTypedArray())),
    )
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val retainedAnchor = initialItems[9]
    scrollToComponent(scrollPane, factory.row(PluginSectionId.Installed, retainedAnchor).component)
    val query = PluginsQueryState("plugin 10", "plugin 10", revision = 1)
    controller.setQuery(query)
    view.render(controller.state.value)

    val resultItems = initialItems.drop(9)
    controller.replaceSourceState(
      query = query,
      updatedSections = listOf(section(PluginSectionId.Installed, *resultItems.toTypedArray())),
      mayEstablishSelection = true,
    )
    view.render(controller.state.value)

    val selectedRow = factory.row(PluginSectionId.Installed, retainedAnchor)
    assertThat(selectedRow.selected).isTrue()
    assertRowVisibleBelowStickyHeader(scrollPane, selectedRow.component)
    view.close()
  }

  @Test
  fun `keyboard navigation reveals a row below the sticky header`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..20).map { item("plugin.$it") }
    val controller = UnifiedPluginsPageController(listOf(section(PluginSectionId.Installed, *items.toTypedArray())))
    controller.setSectionExpanded(PluginSectionId.Installed, true)
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    val scrollPane = componentsOfType(view.component, JBScrollPane::class.java).single()
    val firstRow = factory.row(PluginSectionId.Installed, items.first()).component
    val bounds = SwingUtilities.convertRectangle(firstRow, Rectangle(firstRow.size), scrollPane.viewport.view)
    scrollPane.viewport.viewPosition = Point(0, bounds.y - JBUI.scale(20))
    assertThat(bounds.y - scrollPane.viewport.viewPosition.y).isLessThan(JBUI.scale(40))

    view.revealKeyboardSelection(PluginOccurrenceId(PluginSectionId.Installed, items.first().pluginId))

    assertRowVisibleBelowStickyHeader(scrollPane, firstRow)
    view.close()
  }

  @Test
  fun `filtered one-row sections do not shrink real rows below preferred height`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val firstItem = item("first.plugin")
    val secondItem = item("second.plugin")
    val controller = UnifiedPluginsPageController(
      listOf(
        section(PluginSectionId.Installed, firstItem, item("filtered.installed.plugin")),
        section(PluginSectionId.Bundled, secondItem, item("filtered.bundled.plugin")),
      )
    )
    val view = createView(factory)
    view.render(controller.state.value)
    prepareForScrolling(view)

    controller.updateSections(
      listOf(
        section(PluginSectionId.Installed, firstItem),
        section(PluginSectionId.Bundled, secondItem),
      )
    )
    view.render(controller.state.value)

    val firstRow = factory.row(PluginSectionId.Installed, firstItem).component
    val secondRow = factory.row(PluginSectionId.Bundled, secondItem).component
    val firstSection = firstRow.parent.parent as JComponent
    val secondSection = secondRow.parent.parent as JComponent
    val sectionsPanel = firstSection.parent as JComponent

    sectionsPanel.setSize(sectionsPanel.width, sectionsPanel.preferredSize.height - 1)
    layoutRecursively(sectionsPanel)

    val firstRowBounds = SwingUtilities.convertRectangle(firstRow, Rectangle(firstRow.size), firstSection)
    assertThat(firstSection.height).isEqualTo(firstSection.preferredSize.height)
    assertThat(firstRow.height).isEqualTo(firstRow.preferredSize.height)
    assertThat(firstRowBounds.y + firstRowBounds.height).isLessThanOrEqualTo(firstSection.height)
    assertThat(firstSection.y + firstSection.height).isLessThanOrEqualTo(secondSection.y)
    view.close()
  }

  @Test
  fun `installing rows reconstruct across collapse and expansion`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val items = (1..4).map { item("installing.$it") }
    val controller = UnifiedPluginsPageController()
    controller.updateSection(section(PluginSectionId.Installing, *items.toTypedArray()))
    val view = createView(factory)
    view.render(controller.state.value)

    assertThat(factory.activeRows.keys.map { it.pluginId }).containsExactlyElementsOf(items.map { it.pluginId })
    val expandedRow = factory.row(PluginSectionId.Installing, items.last())

    controller.setSectionExpanded(PluginSectionId.Installing, false)
    view.render(controller.state.value)
    assertThat(expandedRow.closeCount).isEqualTo(1)
    assertThat(factory.activeRows.keys.map { it.pluginId }).doesNotContain(items.last().pluginId)

    controller.setSectionExpanded(PluginSectionId.Installing, true)
    view.render(controller.state.value)
    assertThat(factory.row(PluginSectionId.Installing, items.last())).isNotSameAs(expandedRow)
    view.close()
  }

  @Test
  fun `details follow section mode and detach before selected rows close`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val factory = RecordingRowFactory()
    val details = RecordingDetailsPresenter()
    val controller = UnifiedPluginsPageController()
    val installedItem = item("installed.plugin")
    controller.updateSection(section(PluginSectionId.Installed, installedItem))
    val view = createView(factory, details)

    view.render(controller.state.value)
    val firstRow = factory.row(PluginSectionId.Installed, installedItem)
    assertThat(details.mode).isEqualTo(PluginDetailsMode.LOCAL)
    assertThat(details.selection.single().row).isSameAs(firstRow)

    val renamedItem = installedItem.copy(name = "Renamed")
    controller.updateSection(section(PluginSectionId.Installed, renamedItem))
    view.render(controller.state.value)
    val replacement = factory.row(PluginSectionId.Installed, renamedItem)

    assertThat(details.releaseCloseCounts).containsExactly(0)
    assertThat(firstRow.closeCount).isEqualTo(1)
    assertThat(details.selection.single().row).isSameAs(replacement)

    controller.updateSection(section(PluginSectionId.Installed))
    view.render(controller.state.value)
    assertThat(details.mode).isEqualTo(PluginDetailsMode.LOCAL)
    assertThat(details.selection).isEmpty()

    val marketplaceItem = item("marketplace.plugin")
    controller.setQuery(PluginsQueryState("marketplace", "marketplace", 1))
    controller.updateSection(section(PluginSectionId.Marketplace, marketplaceItem))
    view.render(controller.state.value)
    val marketplaceRow = factory.row(PluginSectionId.Marketplace, marketplaceItem)
    assertThat(details.mode).isEqualTo(PluginDetailsMode.MARKETPLACE)
    assertThat(details.selection.single().row).isSameAs(marketplaceRow)

    view.close()
    assertThat(details.closeCount).isEqualTo(1)
    assertThat(details.selectedRowCloseCountAtClose).isZero()
    assertThat(marketplaceRow.closeCount).isEqualTo(1)
  }

  private fun createView(
    factory: PluginRowFactory,
    details: PluginDetailsPresenter? = null,
    onBundledCategoryAction: (BundledPluginCategoryGroupState) -> Unit = {},
    createBundledCategoryPromotion: (String) -> JComponent? = { null },
    onSectionExpansionChanged: (PluginSectionId, Boolean) -> Unit = { _, _ -> },
  ): UnifiedPluginsPageView {
    return UnifiedPluginsPageView(
      {},
      {},
      onSectionExpansionChanged,
      factory,
      details,
      onBundledCategoryAction = onBundledCategoryAction,
      createBundledCategoryPromotion = createBundledCategoryPromotion,
    )
  }

  private fun section(id: PluginSectionId, vararg items: PluginItemState): PluginSectionState {
    return PluginSectionState(id = id, items = items.toList())
  }

  private fun item(pluginId: String, category: String? = null): PluginItemState {
    val id = PluginId.getId(pluginId)
    val model = PluginNodeModelBuilderFactory.createBuilder(id).setName(pluginId).build()
    return PluginItemState(id, pluginId, modelHandle = PluginItemModelHandle(model), searchCategory = category)
  }

  private fun categoryHeaders(view: UnifiedPluginsPageView): List<JPanel> {
    return componentsOfType(view.component, JPanel::class.java).filter { panel ->
      panel.accessibleContext.accessibleName == "Languages" || panel.accessibleContext.accessibleName == "Tools"
    }
  }

  private fun categoryAction(header: JComponent): AnAction {
    val group = componentsOfType(header, ActionButton::class.java).single().action as ActionGroup
    return group.getChildren(null).single()
  }

  private fun updatedText(action: AnAction): String? {
    val event = TestActionEvent.createTestEvent(action)
    action.update(event)
    return event.presentation.text
  }

  private fun prepareForScrolling(view: UnifiedPluginsPageView) {
    view.component.setSize(900, 320)
    layoutRecursively(view.component)
  }

  private fun layoutRecursively(component: Component) {
    if (component !is Container) return
    component.doLayout()
    component.components.forEach(::layoutRecursively)
  }

  private fun scrollToComponent(scrollPane: JBScrollPane, component: JComponent) {
    val bounds = SwingUtilities.convertRectangle(component, Rectangle(0, 0, component.width, component.height), scrollPane.viewport.view)
    scrollPane.viewport.viewPosition = Point(0, bounds.y - ANCHOR_OFFSET)
  }

  private fun componentOffset(scrollPane: JBScrollPane, component: JComponent): Int {
    val point = SwingUtilities.convertPoint(component, Point(), scrollPane.viewport.view)
    return point.y - scrollPane.viewport.viewPosition.y
  }

  private fun assertRowVisibleBelowStickyHeader(scrollPane: JBScrollPane, component: JComponent) {
    val bounds = SwingUtilities.convertRectangle(component, Rectangle(component.size), scrollPane.viewport.view)
    val viewRect = scrollPane.viewport.viewRect
    assertThat(bounds.y).isGreaterThanOrEqualTo(viewRect.y + JBUI.scale(40))
    assertThat(bounds.y + bounds.height).isLessThanOrEqualTo(viewRect.y + viewRect.height)
  }

  private fun <T : Component> componentsOfType(root: Component, type: Class<T>): List<T> {
    val result = ArrayList<T>()
    fun visit(component: Component) {
      if (type.isInstance(component)) result.add(type.cast(component))
      if (component is Container) component.components.forEach(::visit)
    }
    visit(root)
    return result
  }

  private class RecordingRowFactory : PluginRowFactory {
    val activeRows = LinkedHashMap<PluginOccurrenceId, RecordingRow>()
    var renderedOccurrences: List<PluginOccurrenceId> = emptyList()
      private set
    var keyboardOrder: List<JComponent> = emptyList()
      private set

    override fun specification(section: PluginSectionState, item: PluginItemState): PluginRowSpecification<Any> {
      return PluginRowSpecification(section.occurrenceId(item.pluginId), item, item.name.orEmpty())
    }

    override fun createRow(occurrenceId: PluginOccurrenceId, item: PluginItemState, renderKey: Any): PluginRow {
      return RecordingRow().also { activeRows[occurrenceId] = it }
    }

    override fun rowsRendered(bindings: List<PluginRowBinding<PluginRow>>, keyboardOrder: List<JComponent>) {
      this.keyboardOrder = keyboardOrder
      renderedOccurrences = bindings.map(PluginRowBinding<PluginRow>::occurrenceId)
      val activeOccurrences = renderedOccurrences.toSet()
      activeRows.keys.removeIf { it !in activeOccurrences }
    }

    fun row(sectionId: PluginSectionId, item: PluginItemState): RecordingRow {
      return checkNotNull(activeRows[PluginOccurrenceId(sectionId, item.pluginId)])
    }
  }

  private class RecordingRow : PluginRow {
    val actionButton = JButton("Action")
    var lastFocusCause: FocusEvent.Cause? = null
      private set
    override val component: JComponent = object : JPanel() {
      override fun requestFocus(cause: FocusEvent.Cause) {
        lastFocusCause = cause
      }
    }.apply {
      preferredSize = Dimension(200, ROW_HEIGHT)
      minimumSize = Dimension(0, 0)
      isFocusable = true
      add(actionButton)
    }
    var selected = false
      private set
    var closeCount = 0
      private set

    fun setHeight(height: Int) {
      component.preferredSize = Dimension(200, height)
      component.minimumSize = component.preferredSize
    }

    override fun renderSelection(selected: Boolean) {
      this.selected = selected
    }

    override fun close() {
      closeCount++
    }
  }

  private class RecordingDetailsPresenter : PluginDetailsPresenter {
    override val component: JComponent = JPanel()
    var mode: PluginDetailsMode? = null
      private set
    var selection: List<PluginDetailsSelection> = emptyList()
      private set
    val releasedOccurrences = ArrayList<PluginOccurrenceId>()
    val releaseCloseCounts = ArrayList<Int>()
    var closeCount = 0
      private set
    var selectedRowCloseCountAtClose: Int? = null
      private set
    private var closed = false

    override fun render(mode: PluginDetailsMode, selection: List<PluginDetailsSelection>) {
      this.mode = mode
      this.selection = selection
    }

    override fun beforeRowRelease(occurrenceId: PluginOccurrenceId, row: PluginRow) {
      if (closed) return
      check(row is RecordingRow)
      releasedOccurrences.add(occurrenceId)
      releaseCloseCounts.add(row.closeCount)
    }

    override fun close() {
      if (closed) return
      closed = true
      closeCount++
      selectedRowCloseCountAtClose = (selection.lastOrNull()?.row as? RecordingRow)?.closeCount
    }
  }

}
