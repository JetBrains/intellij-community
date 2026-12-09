// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.dsl.listCellRenderer.impl

import com.intellij.ide.IdeBundle
import com.intellij.ide.ui.laf.darcula.ui.DarculaComboBoxUI
import com.intellij.ide.ui.laf.darcula.ui.DarculaOnOffButtonUI
import com.intellij.internal.inspector.PropertyBean
import com.intellij.internal.inspector.UiInspectorContextProvider
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.ListSeparator
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.GroupHeaderSeparator
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.components.OnOffButton
import com.intellij.ui.dsl.builder.impl.checkNull
import com.intellij.ui.dsl.gridLayout.GridLayout
import com.intellij.ui.dsl.gridLayout.HorizontalAlign
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.gridLayout.builders.RowsGridBuilder
import com.intellij.ui.dsl.listCellRenderer.KotlinUIDslRendererComponent
import com.intellij.ui.dsl.listCellRenderer.LcrIconInitParams
import com.intellij.ui.dsl.listCellRenderer.LcrInitParams
import com.intellij.ui.dsl.listCellRenderer.LcrRow
import com.intellij.ui.dsl.listCellRenderer.LcrSeparator
import com.intellij.ui.dsl.listCellRenderer.LcrSwitchInitParams
import com.intellij.ui.dsl.listCellRenderer.LcrTextInitParams
import com.intellij.ui.popup.list.ComboBoxPopup
import com.intellij.ui.popup.list.ListPopupModel
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.util.minimumHeight
import com.intellij.util.ReflectionUtil
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Font
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.Icon
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.plaf.basic.BasicComboPopup
import kotlin.math.max

@ApiStatus.Internal
open class LcrRowImpl<T>(private val renderer: LcrRow<T>.() -> Unit) : LcrRow<T>, ListCellRenderer<T>,
                                                                       ExperimentalUI.NewUIComboBoxRenderer {

  companion object {
    const val DEFAULT_GAP: Int = 6
  }

  private var listCellRendererParams: ListCellRendererParams<T>? = null

  private val rendererCache = RendererCache()
  private val cells = mutableListOf<LcrCellBaseImpl<*>>()
  private var separator: LcrSeparatorImpl? = null
  private var gap = LcrRow.Gap.DEFAULT

  @Deprecated("Will be removed because we want to get rid of swing dependency for RemDev")
  override val list: JList<out T>
    get() = listCellRendererParams!!.list
  override val value: T
    get() = listCellRendererParams!!.value
  override val index: Int
    get() = listCellRendererParams!!.index
  override val selected: Boolean
    get() = listCellRendererParams!!.selected
  override val cellHasFocus: Boolean
    get() = listCellRendererParams!!.cellHasFocus

  override var background: Color? = null
  override var selectionColor: Color? = null
  override var toolTipText: @NlsContexts.Tooltip String? = null
  override var rowHeight: Int? = null
  override var rowWidth: Int? = null
  override var uiInspectorContext: List<PropertyBean>? = null
  override var selectable: Boolean = true
  override var font: Font = StartupUiUtil.labelFont
  override var copyWholeRow: Boolean = false

  private var foreground: Color = JBUI.CurrentTheme.List.FOREGROUND
  private var isListFocused = false

  override fun gap(gap: LcrRow.Gap) {
    this.gap = gap
  }

  override fun icon(icon: Icon, init: (LcrIconInitParams.() -> Unit)?) {
    val initParams = LcrIconInitParams()
    initParams.accessibleName = (icon as? Accessible)?.accessibleContext?.accessibleName
    if (init != null) {
      initParams.init()
    }

    add(LcrIconImpl(initParams, false, gap, icon))
  }

  override fun text(text: @Nls String, init: (LcrTextInitParams.() -> Unit)?) {
    val initParams = LcrTextInitParamsImpl(foreground, font)
    initParams.accessibleName = text
    if (init != null) {
      initParams.init()
    }

    add(LcrSimpleColoredTextImpl(initParams, true, gap, text, foreground, isListFocused))
  }

  override fun switch(isOn: Boolean, init: (LcrSwitchInitParams.() -> Unit)?) {
    val initParams = LcrSwitchInitParams()
    initParams.accessibleName = if (isOn) IdeBundle.message("ui.button.on") else IdeBundle.message("ui.button.off")
    if (init != null) {
      initParams.init()
    }

    add(LcrSwitchImpl(initParams, true, gap, isOn))
  }

  override fun separator(init: LcrSeparator.() -> Unit) {
    checkNull(separator) { "Separator is defined already" }

    val separator = LcrSeparatorImpl()
    separator.init()
    this.separator = separator
  }

  override fun getListCellRendererComponent(
    list: JList<out T>,
    value: T,
    index: Int,
    isSelected: Boolean,
    cellHasFocus: Boolean,
  ): Component {
    val renderingType = getRenderingType(list, index)

    cells.clear()
    listCellRendererParams = ListCellRendererParams(list, value, index, isSelected, cellHasFocus)
    resetState(renderingType)

    val enabled = if (renderingType == RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM) {
      getComboBox(list)?.isEnabled ?: (list.getClientProperty(DarculaComboBoxUI.COLLAPSED_VALUE_DISABLED) != true)
    }
    else {
      list.isEnabled
    }

    renderer()

    val cellsTypes = cells.map { it.type }
    val result = rendererCache.getRootPanel(cellsTypes)

    result.listSeparator = if (separator == null) null else ListSeparator(separator!!.text)

    @Suppress("UNCHECKED_CAST")
    val model = list.model
    val listSeparator = if (model is ListPopupModel<T>) {
      if (model.isSeparatorAboveOf(value)) ListSeparator(model.getCaptionAboveOf(value)) else null
    }
    else {
      if (renderingType == RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM || separator == null) null
      else ListSeparator(separator!!.text)
    }
    val selectionModel = list.selectionModel
    val roundSelectionTop = selectionModel == null ||
                            listSeparator != null ||
                            index <= 0 ||
                            !selectionModel.isSelectedIndex(index - 1)
    val roundSelectionBottom = selectionModel == null ||
                               model == null || index >= model.size - 1 ||
                               !selectionModel.isSelectedIndex(index + 1)

    result.applySeparator(listSeparator, index == 0, list)
    result.setToolTipText(toolTipText)
    result.providerUiInspectorContext = uiInspectorContext
    result.copyWholeRow = copyWholeRow
    result.selectable = selectable

    var minHeight = 0

    for ((i, cell) in cells.withIndex()) {
      val component = result.applyCellConstraints(i, cell, if (i == 0) 0 else getGapValue(cell.beforeGap))
      cell.apply(component, enabled, list, isSelected)

      if (rowHeight == null) {
        val cellMinHeight = when (cell) {
          is LcrIconImpl -> cell.icon.iconHeight
          is LcrSimpleColoredTextImpl -> component.getFontMetrics(cell.initParams.font).height
          is LcrSwitchImpl -> component.minimumHeight
        }
        minHeight = max(minHeight, cellMinHeight)
      }
    }

    applyRowStyle(result, renderingType, rowHeight ?: (minHeight + JBUIScale.scale(2)), rowWidth, roundSelectionTop, roundSelectionBottom)

    // Free references
    listCellRendererParams = null

    return result
  }

  /**
   * Resets all modifiable fields into the initial state
   */
  private fun resetState(renderingType: RenderingType) {
    val list = listCellRendererParams!!.list
    // The list is not focused when isSwingPopup = false
    isListFocused = renderingType.isComboBoxPopup() || RenderingUtil.isFocused(list)

    separator = null
    gap = LcrRow.Gap.DEFAULT

    if (renderingType == RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM) {
      background = null
      selectionColor = null
    }
    else {
      background = list.background
      selectionColor = if (selected) JBUI.CurrentTheme.List.Selection.background(isListFocused) else null
    }

    toolTipText = null
    rowHeight = JBUI.CurrentTheme.List.rowHeight()
    rowWidth = null
    uiInspectorContext = null
    selectable = true
    font = StartupUiUtil.labelFont
    copyWholeRow = false
    foreground = if (selected) JBUI.CurrentTheme.List.Selection.foreground(isListFocused) else RenderingUtil.getForeground(list)
  }

  private fun applyRowStyle(
    rendererPanel: RendererPanel, renderingType: RenderingType, rowHeight: Int, rowWidth: Int?,
    roundSelectionTop: Boolean, roundSelectionBottom: Boolean,
  ) {
    if (ExperimentalUI.isNewUI()) {
      if (renderingType == RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM) {
        rendererPanel.initCollapsedComboBoxItem()
      }
      else {
        rendererPanel.initItem(background, if (selected) selectionColor else null,
                               rowHeight, rowWidth,
                               roundSelectionTop, roundSelectionBottom)
      }
    }
    else {
      if (renderingType == RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM) {
        rendererPanel.initOldUICollapsedComboBoxItem()
      }
      else {
        rendererPanel.initOldUIItem(if (selected) selectionColor else background)
      }
    }
  }

  private fun add(lcrCell: LcrCellBaseImpl<*>) {
    cells.add(lcrCell)
    gap = LcrRow.Gap.DEFAULT
  }

  private fun getGapValue(gap: LcrRow.Gap): Int {
    return when (gap) {
      LcrRow.Gap.DEFAULT -> DEFAULT_GAP
      LcrRow.Gap.NONE -> 0
    }
  }

  private fun getRenderingType(list: JList<*>, index: Int): RenderingType {
    return when {
      index == -1 -> RenderingType.COLLAPSED_SELECTED_COMBO_BOX_ITEM
      list.getClientProperty(JBPopup.KEY) is ComboBoxPopup<*> -> RenderingType.IJ_COMBO_BOX_POPUP
      UIUtil.getParentOfType(BasicComboPopup::class.java, list) != null -> RenderingType.SWING_COMBO_BOX_POPUP
      else -> RenderingType.LIST
    }
  }

  /**
   * Uses reflection as a workaround, don't call frequently
   */
  private fun getComboBox(list: JList<*>): JComboBox<*>? {
    val popup = UIUtil.getParentOfType(BasicComboPopup::class.java, list) ?: return null
    try {
      val field = ReflectionUtil.findField(BasicComboPopup::class.java, JComboBox::class.java, "comboBox")
      return field.get(popup) as JComboBox<*>?
    }
    catch (_: ReflectiveOperationException) {
      return null
    }
  }
}

private data class ListCellRendererParams<T>(
  val list: JList<out T>,
  val value: T,
  val index: Int,
  val selected: Boolean,
  val cellHasFocus: Boolean,
)

/**
 * Unique key for different row configurations
 */
private data class RowKey(val types: List<LcrCellBaseImpl.Type>)

private class RendererCache {

  private val cache = HashMap<RowKey, RendererPanel>()

  fun getRootPanel(types: List<LcrCellBaseImpl.Type>): RendererPanel {
    val key = RowKey(types)
    return cache.getOrPut(key) {
      RendererPanel(key)
    }
  }
}

private class RendererPanel(key: RowKey) :
  JPanel(BorderLayout()), KotlinUIDslRendererComponent, UiInspectorContextProvider, ComboBox.SelectableItem {

  private val cellsLayout = GridLayout()

  /**
   * Cells panel allows trimming components that could go outside selection
   */
  private val cellsPanel = JPanel(cellsLayout)

  private val selectablePanel = SelectablePanel()
  private val separator = GroupHeaderSeparator(if (ExperimentalUI.isNewUI()) JBUI.CurrentTheme.Popup.separatorLabelInsets()
                                               else JBUI.insets(UIUtil.getListCellVPadding(), UIUtil.getListCellHPadding()))
  var providerUiInspectorContext: List<PropertyBean>? = null
  var copyWholeRow: Boolean = false
  var selectable: Boolean = true

  init {
    add(separator, BorderLayout.NORTH)
    add(selectablePanel, BorderLayout.CENTER)

    cellsPanel.isOpaque = false
    selectablePanel.layout = BorderLayout()
    selectablePanel.add(cellsPanel, BorderLayout.CENTER)

    val builder = RowsGridBuilder(cellsPanel)
    builder.resizableRow()
    for (type in key.types) {
      builder.cell(type.createInstance())
    }
  }

  override fun getUiInspectorContext(): List<PropertyBean?> {
    return providerUiInspectorContext ?: emptyList()
  }

  override fun isSelectable(): Boolean {
    return selectable
  }

  override var listSeparator: ListSeparator? = null

  override fun getCopyText(): @NlsSafe String {
    if (copyWholeRow) {
      return getWholeRowAsText()
    }

    // Find the first component with non-trivial text
    for (component in cellsPanel.components) {
      val result = when (component) {
        is SimpleColoredComponent -> component.getCharSequence(true).toString()
        is JLabel,
        is OnOffButton,
          -> null
        else -> error("Unsupported component type: ${component.javaClass.name}")
      }

      if (!result.isNullOrEmpty()) {
        return result
      }
    }

    return ""
  }

  override fun getBaseline(width: Int, height: Int): Int {
    val patchedLabels = mutableListOf<Pair<JLabel, String>>()
    val baselineComponents = cellsPanel.components
      .filter { cellsLayout.getConstraints(it as JComponent)!!.baselineAlign }

    // JLabel doesn't have baseline if empty. Workaround similar like in BasicComboBoxUI.getBaseline method
    for (component in baselineComponents) {
      if (component is JLabel && component.text.isNullOrEmpty()) {
        patchedLabels += component to component.text
        component.text = " "
      }
    }
    selectablePanel.setSize(width, height)
    selectablePanel.doLayout()
    cellsPanel.doLayout()
    var result = -1
    for (component in baselineComponents) {
      val componentBaseline = component.getBaseline(component.width, component.height)
      if (componentBaseline >= 0) {
        result = max(result, cellsPanel.y + component.y + componentBaseline)
      }
    }

    // Restore values
    for ((label, text) in patchedLabels) {
      label.text = text
    }
    return result
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = object : AccessibleJPanel() {
        override fun getAccessibleRole(): AccessibleRole = AccessibleRole.LABEL
        override fun getAccessibleName(): String {
          val names = cellsPanel.components
            .map { it.accessibleContext.accessibleName?.trim() }
            .filter { !it.isNullOrEmpty() }

          // Comma gives a good pause between unrelated texts for readers on Windows and macOS
          @Suppress("HardCodedStringLiteral")
          return names.joinToString(", ")
        }
      }
    }
    return accessibleContext
  }

  fun applySeparator(listSeparator: ListSeparator?, isHideLine: Boolean, list: JList<*>) {
    separator.isVisible = listSeparator != null
    if (listSeparator != null) {
      separator.caption = listSeparator.text
      separator.isHideLine = isHideLine

      // Set background for separator
      background = list.background
    }
  }

  fun applyCellConstraints(i: Int, cell: LcrCellBaseImpl<*>, leftGap: Int): JComponent {
    val result = cellsPanel.getComponent(i) as JComponent
    val constraints = cellsLayout.getConstraints(result)!!

    val topOffset = when (cell) {
      is LcrIconImpl -> 0

      is LcrSwitchImpl -> if ((result as? OnOffButton)?.ui is DarculaOnOffButtonUI) 0 else 1

      // Add 1 pixel above, which gives better vertical alignment in case odd row height
      is LcrSimpleColoredTextImpl,
        -> 1
    }

    val gaps = UnscaledGaps(top = topOffset, left = leftGap)
    val horizontalAlign = when (cell.initParams.align) {
      null, LcrInitParams.Align.LEFT -> HorizontalAlign.LEFT
      LcrInitParams.Align.CENTER -> HorizontalAlign.CENTER
      LcrInitParams.Align.RIGHT -> HorizontalAlign.RIGHT
    }
    val baselineAlign = cell.baselineAlign

    if (constraints.gaps != gaps || constraints.horizontalAlign != horizontalAlign || constraints.baselineAlign != baselineAlign) {
      val newConstrains = constraints.copy(gaps = gaps, horizontalAlign = horizontalAlign, baselineAlign = baselineAlign)
      cellsLayout.setComponentConstrains(result, newConstrains)
    }

    val resizableColumn = cell.initParams.align != null
    if (resizableColumn) {
      cellsLayout.rootGrid.resizableColumns += i
    }
    else {
      cellsLayout.rootGrid.resizableColumns -= i
    }

    return result
  }

  /**
   * Init renderer for selected item in collapsed ComboBox component
   */
  fun initCollapsedComboBoxItem() {
    with(selectablePanel) {
      isOpaque = false
      selectionArc = 0
      selectionInsets = JBInsets.emptyInsets()
      border = null
      preferredHeight = null
      background = null
      selectionColor = null
    }
  }

  fun initItem(
    background: Color?, selectionColor: Color?, rowHeight: Int, rowWidth: Int?,
    roundSelectionTop: Boolean, roundSelectionBottom: Boolean,
  ) {
    val leftRightInset = JBUI.CurrentTheme.Popup.Selection.LEFT_RIGHT_INSET.unscaled.toInt()
    val innerInsets = JBUI.CurrentTheme.Popup.Selection.innerInsets().unscaled

    with(selectablePanel) {
      // Update height/insets every time, so IDE scaling is applied
      isOpaque = true
      selectionArc = JBUI.CurrentTheme.Popup.Selection.ARC.get()
      selectionInsets = JBInsets.create(0, leftRightInset)
      border = JBUI.Borders.empty(0, innerInsets.left + leftRightInset, 0, innerInsets.right + leftRightInset)
      preferredHeight = rowHeight
      preferredWidth = rowWidth
      selectionArcCorners = when {
        roundSelectionTop && roundSelectionBottom -> SelectablePanel.SelectionArcCorners.ALL
        roundSelectionTop -> SelectablePanel.SelectionArcCorners.TOP
        roundSelectionBottom -> SelectablePanel.SelectionArcCorners.BOTTOM
        else -> SelectablePanel.SelectionArcCorners.NONE
      }
      this.background = background
      this.selectionColor = selectionColor
    }
  }

  fun initOldUICollapsedComboBoxItem() {
    with(selectablePanel) {
      border = null
      background = null
      selectionColor = null
    }
  }

  fun initOldUIItem(background: Color?) {
    with(selectablePanel) {
      border = JBUI.Borders.empty(UIUtil.getListCellVPadding(), UIUtil.getListCellHPadding())
      this.background = background
      selectionColor = null
    }
  }

  private fun getWholeRowAsText(): @NlsSafe String {
    val result = mutableListOf<String?>()

    for (component in cellsPanel.components) {
      when (component) {
        is SimpleColoredComponent -> result += component.getCharSequence(true).toString()
        is JLabel -> {
          // No text for icons, see [LcrCellBaseImpl.Type.ICON]
        }
        is OnOffButton -> result += if (component.isSelected) component.onText else component.offText
        else -> error("Unsupported component type: ${component.javaClass.name}")
      }
    }

    return result.filter { !it.isNullOrBlank() }.joinToString(separator = " ")
  }
}

private enum class RenderingType {
  LIST,

  /**
   * [ComboBox.isSwingPopup] = true
   */
  SWING_COMBO_BOX_POPUP,

  /**
   * [ComboBox.isSwingPopup] = false
   */
  IJ_COMBO_BOX_POPUP,

  /**
   * index == -1: ComboBox is rendering the selected item in the collapsed state or for some technical purposes
   */
  COLLAPSED_SELECTED_COMBO_BOX_ITEM;

  fun isComboBoxPopup(): Boolean {
    return when (this) {
      SWING_COMBO_BOX_POPUP,
      IJ_COMBO_BOX_POPUP,
        -> true
      else -> false
    }
  }
}
