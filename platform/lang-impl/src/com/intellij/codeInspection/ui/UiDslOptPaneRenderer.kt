// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ui

import com.intellij.codeInsight.generation.MemberChooserObject
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hint.HintUtil
import com.intellij.codeInspection.options.CustomComponentExtension
import com.intellij.codeInspection.options.LocMessage
import com.intellij.codeInspection.options.OptCheckbox
import com.intellij.codeInspection.options.OptCheckboxPanel
import com.intellij.codeInspection.options.OptComponent
import com.intellij.codeInspection.options.OptControl
import com.intellij.codeInspection.options.OptCustom
import com.intellij.codeInspection.options.OptDescribedComponent
import com.intellij.codeInspection.options.OptDropdown
import com.intellij.codeInspection.options.OptExpandableString
import com.intellij.codeInspection.options.OptGroup
import com.intellij.codeInspection.options.OptHorizontalStack
import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.codeInspection.options.OptNumber
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptRadioButton
import com.intellij.codeInspection.options.OptRegularComponent
import com.intellij.codeInspection.options.OptSeparator
import com.intellij.codeInspection.options.OptSettingLink
import com.intellij.codeInspection.options.OptString
import com.intellij.codeInspection.options.OptStringList
import com.intellij.codeInspection.options.OptTabSet
import com.intellij.codeInspection.options.OptTable
import com.intellij.codeInspection.options.OptTableColumn
import com.intellij.codeInspection.options.OptionController
import com.intellij.ide.DataManager
import com.intellij.lang.LangBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionToolbarPosition
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.options.ex.ConfigurableVisitor
import com.intellij.openapi.options.ex.Settings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.refactoring.RefactoringBundle
import com.intellij.ui.CheckBoxList
import com.intellij.ui.CheckBoxListListener
import com.intellij.ui.HyperlinkLabel
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleColoredText
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TableUtil
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.UIBundle
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Placeholder
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.layout.ComponentPredicate
import com.intellij.util.applyIf
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.UIUtil.setEnabledRecursively
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.EventQueue
import java.util.function.Supplier
import javax.swing.ButtonGroup
import javax.swing.ComboBoxModel
import javax.swing.DefaultComboBoxModel
import javax.swing.JComponent
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import kotlin.math.max


@ApiStatus.Internal
class UiDslOptPaneRenderer : OptionPaneRenderer {

  /**
   * @param refreshPane renders the whole pane again. See [CustomComponentExtensionWithSwingRenderer.render].
   * @param selectAllButtons adds "Select all" and "Unselect all" under each list of checkboxes, see [renderSelectAllButtons]
   */
  private data class RendererContext(val controller: OptionController,
                                     val parent: Disposable,
                                     val project: Project,
                                     val selectAllButtons: Boolean,
                                     val refreshPane: Runnable) {
    /** The checkboxes of the pane by bindId. */
    val checkBoxes: MutableMap<String, JBCheckBox> = HashMap()

    fun getOption(bindId: String): Any? = controller.getOption(bindId)
    fun setOption(bindId: String, value: Any) {
      controller.setOption(bindId, value)
      optionListeners.forEach { it() }
    }

    /** Run after each [setOption], so a validator that reads another option checks the current value of it. */
    val optionListeners: MutableList<() -> Unit> = ArrayList()

    /** The radio buttons of the pane by bindId. [groupRadioButtons] joins the buttons of each bindId. */
    val radioButtons: MutableMap<String, MutableList<JBRadioButton>> = LinkedHashMap()

    /**
     * Puts the radio buttons of each bindId into one [ButtonGroup].
     * Call it after the whole pane is built, because UI DSL assigns its own button group to each radio button in the end.
     */
    fun groupRadioButtons() {
      for (buttons in radioButtons.values) {
        val group = ButtonGroup()
        buttons.forEach(group::add)
      }
    }
  }

  override fun render(controller: OptionController,
                      pane: Supplier<OptPane>,
                      parent: Disposable,
                      project: Project): JComponent = render(controller, pane, parent, project, selectAllButtons = false)

  override fun renderWithAdditionalCustomization(controller: OptionController,
                                                 pane: Supplier<OptPane>,
                                                 parent: Disposable,
                                                 project: Project): JComponent = render(controller, pane, parent, project, selectAllButtons = true)

  private fun render(controller: OptionController,
                     pane: Supplier<OptPane>,
                     parent: Disposable,
                     project: Project,
                     selectAllButtons: Boolean): JComponent {
    lateinit var contentPlaceholder: Placeholder
    val holder = panel {
      row {
        contentPlaceholder = placeholder()
          .align(Align.FILL)
          .resizableColumn()
      }.resizableRow()
    }.apply { registerValidators(parent) }

    var contentDisposable: Disposable? = null
    fun renderContent() {
      contentDisposable?.let { Disposer.dispose(it) }
      val disposable = Disposer.newDisposable(parent)
      contentDisposable = disposable
      val context = RendererContext(controller, disposable, project, selectAllButtons) { renderContent() }
      contentPlaceholder.component = panel {
        val components = pane.get().components
        components.forEachIndexed { i, component ->
          render(component, context, i == 0, component.hasBottomGap)
        }
        renderSelectAllButtons(components, context)
      }
      context.groupRadioButtons()
    }
    renderContent()
    return holder
  }

  /**
   * Renders an [OptComponent].
   *
   * @param isFirst true if the component is first in a hierarchy (then [OptGroup] doesn't need a top gap)
   * @param withBottomGap true if the component is the last of a group which should have a bottom gap
   */
  private fun Panel.render(component: OptRegularComponent,
                           context: RendererContext,
                           isFirst: Boolean = false,
                           withBottomGap: Boolean = false) {
    when (component) {
      // UI DSL requires a buttons group around a radio button. RendererContext.groupRadioButtons groups the radio buttons later.
      is OptRadioButton -> buttonsGroup { renderOptRow(component, context, withBottomGap) }

      is OptControl, is OptTable, is OptSettingLink, is OptCustom -> {
        renderOptRow(component, context, withBottomGap)
      }

      is OptGroup -> {
        panel {
          row { label(component.label.label()) }
            .apply { if (isFirst) topGap(TopGap.SMALL) }
          indent {
            component.children.forEachIndexed { i, child -> render(child, context, i == 0, i == component.children.lastIndex) }
            renderSelectAllButtons(component.children, context)
          }
        }
      }

      is OptSeparator -> separator()

      is OptTabSet -> {
        row {
          val tabbedPane = JBTabbedPane(SwingConstants.TOP)
          component.children.forEach { tab ->
            tabbedPane.add(tab.label.label(), com.intellij.ui.dsl.builder.panel {
              tab.children.forEachIndexed { i, tabComponent ->
                render(tabComponent, context, i == 0, tabComponent.hasBottomGap)
              }
            })
          }
          cell(tabbedPane)
            .align(Align.FILL)
            .resizableColumn()
        }
          .resizableRow()
      }

      is OptHorizontalStack -> buttonsGroup {
        row {
          component.children.forEach { child ->
            val splitLabel = child.splitLabel
            if (splitLabel != null && splitLabel.prefix.isNotBlank()) {
              label(splitLabel.prefix).gap(RightGap.SMALL)
            }
            val cell = renderOptCell(child, context)
            if (splitLabel != null && splitLabel.suffix.isNotBlank()) {
              cell.gap(RightGap.SMALL)
              label(splitLabel.suffix)
            }
          }
        }
      }
      is OptCheckboxPanel -> {
        row {
          val panels = mutableListOf<Panel>()
          val list: CheckBoxList<String> = CheckBoxList<String>(CheckBoxListListener { index, value ->
            panels[index].enabled(value)
            context.setOption(component.children[index].bindId, value)
          })
            .apply {
              installCellRenderer {
                it.apply { border = JBUI.Borders.empty(0, 4) }
              }
              // Add checkboxes
              component.children.forEach { checkbox ->
                addItem(checkbox.bindId, checkbox.label.label(), context.getOption(checkbox.bindId) == true)
              }
              // Show the correct panel on checkbox selection
              addListSelectionListener {
                panels.forEachIndexed { index, panel -> panel
                  .visible(index == selectedIndex)
                  .enabled(isEnabled && isItemSelected(index))
                }
              }
              border = JBUI.Borders.customLine(JBColor.namedColor("Borders.color"))
            }
          cell(list)
          // panel containing one panel for each checkbox, only one visible at a time
          panel {
            for (child in component.children) {
              row {
                panels.add(panel {
                  child.children.forEachIndexed { i, component ->
                    render(component, context, i == 0)
                  }
                })
              }
            }
          }
            .align(Align.FILL)
          panels.forEach { it.visible(false) }
          // Default list selection
          list.selectedIndex = 0
        }
      }
    }
  }

  /**
   * Adds "Select all" and "Unselect all" under [components] when they are a list of checkboxes: two or more checkboxes and nothing else.
   * The buttons change only these checkboxes. A checkbox under one of them keeps its state.
   *
   * For example, the buttons stand under the first group, and not under the second:
   * ```
   * Members to be pulled up         Options
   *   [x] foo()                       [x] Use getters
   *         [ ] Make abstract         Prefix: [my]
   *   [ ] bar()
   * ```
   * "Select all" chooses `foo()` and `bar()`. It does not change "Make abstract".
   */
  private fun Panel.renderSelectAllButtons(components: List<OptRegularComponent>, context: RendererContext) {
    if (!context.selectAllButtons || components.size < 2 || components.any { it !is OptCheckbox }) return
    val bindIds = components.map { (it as OptCheckbox).bindId }
    fun selectAll(selected: Boolean) {
      bindIds.forEach { context.checkBoxes[it]?.isSelected = selected }
    }
    // No mnemonics: a form can have several lists, and their buttons would have the same mnemonics.
    row {
      button(UIUtil.removeMnemonic(RefactoringBundle.message("select.all.button"))) { selectAll(true) }
      button(UIUtil.removeMnemonic(RefactoringBundle.message("unselect.all.button"))) { selectAll(false) }
    }
  }

  private fun Panel.renderOptRow(component: OptRegularComponent, context: RendererContext, withBottomGap: Boolean = false) {
    val splitLabel = component.splitLabel
    val nestedInRow = component.nestedInRow
    lateinit var cell: Cell<JComponent>
    when {
      // Split label
      splitLabel != null && splitLabel.suffix.isNotBlank() -> {
        row {
          label(splitLabel.prefix)
            .gap(RightGap.SMALL)
          cell = renderOptCell(component, context)
            .gap(RightGap.SMALL)
          label(splitLabel.suffix)
        }
      }
      // Split label with null suffix
      splitLabel?.prefix != null -> row(splitLabel.prefix) { cell = renderOptCell(component, context) }
      // No row label (align left, control handles the label)
      else -> row { cell = renderOptCell(component, context) }
    }
      .layout(RowLayout.PARENT_GRID)
      .applyIf(withBottomGap) { bottomGap(BottomGap.SMALL) }
      .applyIf(component.hasResizableRow) { resizableRow() }
      .applyIf(component is OptNumber || component is OptString || component is OptCheckbox || component is OptRadioButton) {
        (component as OptDescribedComponent).description()?.let {
          cell.contextHelp(HtmlBuilder().append(it).toString())
        }
        this
      }
      .apply {
        nestedInRow?.let { nested ->
          val checkbox = cell.component as JBCheckBox
          renderOptCell(nested, context)
            .enabledIf(toggleButtonPredicate(checkbox))
        }
      }

    // Nested components
    component.nestedControls?.let { nested ->
      val controlsToRender = nested.drop(if (nestedInRow != null) 1 else 0)
      val group = indent {
        controlsToRender
          .forEachIndexed { i, component -> render(component, context, i == 0) }
      }
      val button = cell.component
      if (controlsToRender.isNotEmpty() && button is JToggleButton) {
        group.enabledIf(toggleButtonPredicate(button))
      }
    }
  }

  private fun toggleButtonPredicate(button: JToggleButton) = object : ComponentPredicate() {
    override fun invoke(): Boolean = button.isSelected && button.isEnabled
    override fun addListener(listener: (Boolean) -> Unit) {
      button.addChangeListener { listener(invoke()) }
    }
  }

  private fun Row.renderOptCell(component: OptRegularComponent, context: RendererContext): Cell<JComponent> {
    return when (component) {
        is OptCheckbox -> {
          checkBox(component.label.label())
            .selected(context.getOption(component.bindId) as Boolean)
            .applyToComponent { context.checkBoxes[component.bindId] = this }
            .onChanged { context.setOption(component.bindId, it.isSelected) }
        }

        is OptRadioButton -> {
          val value = context.getOption(component.bindId)
            ?: throw NullPointerException("OptRadioButton value can't be initialized with 'null'.")
          radioButton(component.label.label())
            .selected(component.isSelectedFor(value))
            .applyToComponent { context.radioButtons.getOrPut(component.bindId) { mutableListOf() }.add(this) }
            .onChanged { if (it.isSelected) context.setOption(component.bindId, convertItem(component.key, value.javaClass)) }
        }

        is OptString -> {
          textField()
            .applyToComponent {
              if (component.width > 0) columns = component.width
              text = context.getOption(component.bindId) as String? ?: ""
            }
            .validationOnInput { textField ->
              component.validator?.getErrorMessage(context.project, textField.text)?.let { error(it) }
            }
            .onChanged {
              context.setOption(component.bindId, it.text)
            }
        }

        is OptExpandableString -> {
          expandableTextField({s -> s.split(component.separator).toMutableList()},
                              {list -> list.joinToString(component.separator)})
            .label(component.label.label(), position = LabelPosition.TOP)
            .resizableColumn()
            .align(Align.FILL)
            .applyToComponent {
              text = context.getOption(component.bindId) as String? ?: ""
            }
            .onChanged {
              context.setOption(component.bindId, it.text)
            }
            .description(component.description)
        }

        is OptNumber -> {
          val value = context.getOption(component.bindId)
          if (value is Double) {
            doubleTextField(component.minValue.toDouble(), component.maxValue.toDouble())
              .text(value.toString())
              .onChanged {
                try {
                  val number = it.text.toDouble()
                  context.setOption(component.bindId, number)
                } catch (_: NumberFormatException) {}
              }
          } else {
            intTextField(component.minValue..component.maxValue)
              .applyToComponent {
                columns = max(component.maxValue.toString().length, component.minValue.toString().length)
              }
              .text(value.toString())
              .onChanged {
                try {
                  val number = it.text.toInt()
                  context.setOption(component.bindId, number)
                } catch (_: NumberFormatException) {}
              }
          }
        }
      
        is OptMultiSelector -> {
          val groups = groupByName(component.elements)
          val elements = groups?.flatMap { it.second } ?: component.elements
          val separators = HashMap<Int, @NlsContexts.Separator String>()
          var groupStart = 0
          groups?.forEach { (name, members) ->
            if (name != null) separators[groupStart] = name
            groupStart += members.size
          }
          val list = JBList(elements).apply {
            cellRenderer = listCellRenderer {
              separators[index]?.let { separator { text = it } }
              (value as? Iconable)?.getIcon(0)?.let {
                icon(it)
              }

              val textAttributes = (value as? MemberChooserObject)?.attributes ?: SimpleTextAttributes.REGULAR_ATTRIBUTES
              text(value.text) {
                speedSearch {}
                attributes = textAttributes
              }

              val secondaryTextAttributes = (value as? MemberChooserObject)?.secondaryTextAttributes ?: SimpleTextAttributes.GRAYED_ATTRIBUTES
              value.secondaryText?.let {
                text(it) {
                  speedSearch {}
                  attributes = secondaryTextAttributes
                }
              }
            }
            addListSelectionListener {
              context.setOption(component.bindId, selectedValuesList)
            }
            selectionMode = when (component.mode) {
              OptMultiSelector.SelectionMode.SINGLE, OptMultiSelector.SelectionMode.SINGLE_OR_EMPTY,
                -> ListSelectionModel.SINGLE_SELECTION
              OptMultiSelector.SelectionMode.MULTIPLE, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY,
                -> ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
            }
            selectedIndices = (context.getOption(component.bindId) as? List<*>)
                                ?.map { elements.indexOf(it) }
                                ?.toList()
                                ?.let { list -> IntArray(list.size) { n -> list[n] } }
                              ?: IntArray(0)
          }
          TreeUIHelper.getInstance().installListSpeedSearch(list) { element -> "${element.text} ${element.secondaryText ?: ""}" }

          val scroll = JBScrollPane(list)
          scroll.minimumSize = JBDimension(350, 150)

          val validator = component.validator
          cell(scroll)
            .align(Align.FILL)
            .apply {
              if (validator == null) return@apply
              validationRequestor { validate -> context.optionListeners.add(validate) }
              validationOnInput {
                @Suppress("UNCHECKED_CAST")
                val selection = context.getOption(component.bindId) as? List<OptMultiSelector.OptElement> ?: emptyList()
                validator.getErrorMessage(selection)?.let { error(it) }
              }
            }
        }

        is OptDropdown -> {
          comboBox(getComboBoxModel(component.options), textListCellRenderer { it?.label?.label() })
            .applyToComponent {
              val option = context.getOption(component.bindId)
              model.selectedItem = if (option is Enum<*>) option.name else option.toString()
            }
            .onChanged { context.setOption(component.bindId, convertItem(
              (it.selectedItem as OptDropdown.Option).key,
              context.getOption(component.bindId)?.javaClass ?: throw NullPointerException("OptDropdown value can't be initialized with 'null'.")
            )) }
            .gap(RightGap.SMALL)
        }

        is OptSettingLink -> {
          val label = HyperlinkLabel(component.displayName.label())
          label.addHyperlinkListener {
            val dataContext = DataManager.getInstance().getDataContext(label)

            val settings = Settings.KEY.getData(dataContext)
            if (settings == null) {
              val prj = context.project
              // Settings dialog was opened without configurable hierarchy tree in the left area
              // (e.g., by invoking "Edit inspection profile setting" fix)
              ShowSettingsUtil.getInstance().showSettingsDialog(
                prj, { conf -> ConfigurableVisitor.getId(conf) == component.configurableID }
              ) { conf -> component.controlLabel?.let { label -> conf.focusOn(label) } }
            }
            else {
              val configurable = settings.find(component.configurableID)
              if (configurable == null) {
                val hint = HintUtil.createInformationLabel(
                  SimpleColoredText(LangBundle.message("label.settings.page.not.found"), SimpleTextAttributes.ERROR_ATTRIBUTES))
                HintManager.getInstance().showHint(hint, RelativePoint.getNorthEastOf(label), HintManager.HIDE_BY_ANY_KEY, 5_000)
                return@addHyperlinkListener
              }
              settings.select(configurable)
              component.controlLabel?.let { configurable.focusOn(it) }
            }
          }
          cell(label)
        }

        is OptStringList -> {
          @Suppress("UNCHECKED_CAST") val list = context.getOption(component.bindId) as MutableList<String>
          val listWithListener = ListWithListener(list) { context.setOption(component.bindId, list) }
          val form = when (val validator = component.validator) {
            is StringValidatorWithSwingSelector -> ListEditForm("", component.label.label(), listWithListener, "", validator::select)
            else -> ListEditForm("", component.label.label(), listWithListener)
          }.also { addColumnValidators(it.table, listOf(component.validator), context.parent, context.project) }
          cell(form.contentPanel)
            .align(Align.FILL)
            .resizableColumn()
            .applyToComponent {
              addPropertyChangeListener {
                if (it.propertyName == "enabled") setEnabledRecursively(this, isEnabled)
              }
            }
            .description(component.description)
        }

        is OptTable -> {
          val columns = component.children.map { stringList ->
            @Suppress("UNCHECKED_CAST") val list = context.getOption(stringList.bindId) as MutableList<String>
            ListWithListener(list) { context.setOption(stringList.bindId, list) }
          }
          val columnNames = component.children.map { column -> column.name.label() }
          val table = ListTable(ListWrappingTableModel(columns, *columnNames.toTypedArray()))
            .also { addColumnValidators(it, component.children.map(OptTableColumn::validator), context.parent, context.project) }
          val panel = ToolbarDecorator.createDecorator(table)
            .setToolbarPosition(ActionToolbarPosition.LEFT)
            .setAddAction { _ ->
              addRowWithSwingSelectors(table, component, context.project)
              EventQueue.invokeLater { editLastRow(table) }
            }
            .setRemoveAction { _ -> TableUtil.removeSelectedItems(table) }
            .disableUpDownActions()
            .setPreferredSize(InspectionOptionsPanel.getMinimumListSize())
            .createPanel()
          cell(panel).apply {
            val label = component.label.label()
            if (label.isNotBlank()) {
              label(label, LabelPosition.TOP)
            }
          }.description(component.description())
            .align(Align.FILL)
        }

        is OptCustom -> {
          val extension = CustomComponentExtension.find(component.componentId) ?: throw IllegalStateException(
            "Unregistered component: " + component.componentId)
          if (extension !is CustomComponentExtensionWithSwingRenderer<*>) {
            throw IllegalStateException("Component does not implement ")
          }
          val customComponent =
            extension.render(extension.deserializeData(component.data), context.controller, context.project, context.refreshPane)
          cell(customComponent)
        }

        is OptCheckboxPanel, is OptGroup, is OptHorizontalStack, is OptSeparator, is OptTabSet -> { throw IllegalStateException("Unsupported nested component: ${component.javaClass}") }
    }
  }

  private fun addRowWithSwingSelectors(table: ListTable, component: OptTable, project: Project?) {
    val tableModel = table.model
    val row = mutableListOf<String>()
    for ((index, child) in component.children.withIndex()) {
      val validator = child.validator
      if (index != 0 || project == null || validator == null || validator !is StringValidatorWithSwingSelector) {
        row.add("")
        continue
      }
      val selected: String? = validator.select(project)
      row.add(selected ?: "")
    }
    tableModel.addRow(*row.toTypedArray())
  }

  private fun editLastRow(table: ListTable) {
    val tableModel = table.model
    val row = tableModel.rowCount - 1
    val selectionModel = table.selectionModel
    selectionModel.setSelectionInterval(row, row)
    IdeFocusManager.getGlobalInstance().doWhenFocusSettlesDown { IdeFocusManager.getGlobalInstance().requestFocus(table, true) }
    val rectangle = table.getCellRect(row, 0, true)
    table.scrollRectToVisible(rectangle)
    table.editCellAt(row, 0)
    val editor = table.cellEditor
    val component = editor.getTableCellEditorComponent(table, tableModel.getValueAt(row, 0), true, row, 0)
    IdeFocusManager.getGlobalInstance().doWhenFocusSettlesDown { IdeFocusManager.getGlobalInstance().requestFocus(component, true) }
  }

  @Suppress("JavaDefaultMethodsNotOverriddenByDelegation")
  private class ListWithListener(val list: MutableList<String>, val changeListener: () -> Unit): MutableList<String> by list {
    override fun removeAt(index: Int): String = list.removeAt(index).also { changeListener() }
    override fun remove(element: String): Boolean = list.remove(element).also { changeListener() }
    override fun add(element: String): Boolean = list.add(element).also { changeListener() }
    override fun set(index: Int, element: String): String = list.set(index, element).also { changeListener() }
  }

  private val OptComponent.splitLabel: LocMessage.PrefixSuffix?
    get() = when (this) {
      is OptString -> splitLabel.splitLabel()
      is OptNumber -> splitLabel.splitLabel()
      is OptDropdown -> splitLabel.splitLabel()
      is OptCustom -> splitLabel.splitLabel()
      else -> null
    }

  private val OptComponent.nestedControls: List<OptRegularComponent>?
    get() = when(this) {
      is OptCheckbox -> children
      is OptRadioButton -> children
      else -> null
    }

  /**
   * Returns the nested component to be rendered in the parent row.
   * This is the case for [OptString], [OptNumber] or [OptDropdown] with blank labels as first checkbox child.
   */
  private val OptComponent.nestedInRow: OptRegularComponent?
    get() {
      if (this !is OptCheckbox) return null
      val child = children.firstOrNull() ?: return null
      val label = child.splitLabel ?: return null
      if (label.prefix.isBlank() && label.suffix.isBlank()) return child
      return null
    }


  private val OptComponent.hasBottomGap: Boolean
    get() = this is OptGroup || this is OptStringList || this is OptTable

  private val OptComponent.hasResizableRow: Boolean
    get() = this is OptStringList || this is OptTable || this is OptMultiSelector

  /**
   * Groups the elements of a multi-selector by [OptMultiSelector.OptElement.getGroupName].
   * The groups keep the order of the first element of each group, and each group keeps the order of its elements.
   * The elements without a group name are a group with the null name.
   *
   * @return the groups, or null if all elements are in one group
   */
  private fun groupByName(elements: List<OptMultiSelector.OptElement>): List<Pair<@Nls String?, List<OptMultiSelector.OptElement>>>? {
    val groups = elements.groupBy { it.groupName }
    if (groups.size < 2) return null
    return groups.toList()
  }

  private fun convertItem(key: String, type: Class<*>): Any {
    @Suppress("UNCHECKED_CAST")
    return when {
      type == Boolean::class.javaObjectType -> key.toBoolean()
      type == Int::class.javaObjectType -> key.toInt()
      type.isEnum -> java.lang.Enum.valueOf(type as Class<out Enum<*>>, key)
      type.superclass.isEnum -> java.lang.Enum.valueOf(type.superclass as Class<out Enum<*>>, key)
      else -> key
    }
  }

  private fun getComboBoxModel(items: MutableList<OptDropdown.Option>): ComboBoxModel<OptDropdown.Option> {
    return object : DefaultComboBoxModel<OptDropdown.Option>(items.toTypedArray()) {
      override fun setSelectedItem(anObject: Any?) {
        if (anObject is String) {
          val index = (0..size).firstOrNull { i -> getElementAt(i)?.key == anObject } ?: return
          super.setSelectedItem(getElementAt(index))
        }
        else {
          super.setSelectedItem(anObject)
        }
      }
    }
  }

  private fun Row.doubleTextField(min: Double, max: Double): Cell<JBTextField> {
    val result = cell(JBTextField())
      .validationOnInput {
        when (it.text.toDoubleOrNull()) {
            null -> error(UIBundle.message("please.enter.a.number"))
            !in min..max -> error(UIBundle.message("please.enter.a.number.from.0.to.1", min, max))
            else -> null
        }
      }
    result.columns(10)
    return result
  }

  private fun Cell<JComponent>.description(description: HtmlChunk?): Cell<JComponent> {
    description?.let {
      comment(it.toString(), 40)
    }
    return this
  }
}