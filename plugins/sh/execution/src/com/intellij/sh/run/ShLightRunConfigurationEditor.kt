// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.ExecutionBundle
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.ui.CommonParameterFragments
import com.intellij.execution.ui.FragmentedSettingsBuilder.TAG_HGAP
import com.intellij.execution.ui.FragmentedSettingsBuilder.TAG_VGAP
import com.intellij.execution.ui.RunnerAndConfigurationAwareSettingsEditor
import com.intellij.execution.ui.TagButton
import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.OptionsBundle
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.sh.ShBundle
import com.intellij.ui.RawCommandLineEditor
import com.intellij.ui.components.DropDownLink
import com.intellij.ui.components.TextComponentEmptyText
import com.intellij.ui.components.fields.ExpandableTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.Placeholder
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.VerticalComponentGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.WrapLayout
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import java.awt.FlowLayout
import java.util.EnumMap
import java.util.function.Supplier
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComponent
import javax.swing.JPanel

private const val LIGHT_EDITOR_REGISTRY_KEY = "sh.run.configuration.light.editor"

/**
 * Edits a [ShRunConfiguration] in a light product mode.
 *
 * The editor shows the script or the command, and the working directory.
 * The "Modify options" popup shows or hides a row of each [ShLightRunOption] and a tag of each [ShLightRunToggleOption].
 * A shown tag sets its [ShLightRunToggleOption] to `true` in the configuration or in its run settings.
 * A row that the popup does not select gives the default value to the configuration.
 * A selected row that the run kind hides keeps its value.
 * The "Add task" link of the "Before launch" row has no action yet.
 */
@ApiStatus.Internal
class ShLightRunConfigurationEditor(private val project: Project) :
  SettingsEditor<ShRunConfiguration>(), RunnerAndConfigurationAwareSettingsEditor {

  companion object {
    /**
     * Returns `true` in a light product mode when the registry key `sh.run.configuration.light.editor` is on.
     */
    @JvmStatic
    fun isEnabled(): Boolean = IdeProductMode.isLight && RegistryManager.getInstance().`is`(LIGHT_EDITOR_REGISTRY_KEY)
  }

  private lateinit var runKindComboBox: ComboBox<RunKind>
  private lateinit var runKindPlaceholder: Placeholder
  private val scriptPathField = createScriptPathField()
  private val scriptTextField = createScriptTextField()
  private val interpreterOptionsField = createCommandLineField(ShBundle.message("sh.run.light.interpreter.options.placeholder"))
  private val argumentsField = createCommandLineField(ShBundle.message("sh.run.light.arguments.placeholder"))
  private val environmentVariablesField = EnvironmentVariablesTextFieldWithBrowseButton(project).apply {
    CommonParameterFragments.setMonospaced(textField)
  }
  private lateinit var workingDirectoryField: TextFieldWithBrowseButton
  private val optionRows = EnumMap<ShLightRunOption, Row>(ShLightRunOption::class.java)
  private val optionTags = EnumMap<ShLightRunToggleOption, TagButton>(ShLightRunToggleOption::class.java)
  private lateinit var tagsRow: Row
  private val selectedOptions = HashSet<ShLightRunOption>()
  private val selectedToggleOptions = HashSet<ShLightRunToggleOption>()
  private val panel = createPanel()

  init {
    updateOptionVisibility()
  }

  override fun resetEditorFrom(configuration: ShRunConfiguration) {
    runKindComboBox.item = if (configuration.isExecuteScriptFile) RunKind.SCRIPT else RunKind.COMMAND
    scriptPathField.text = configuration.scriptPath.orEmpty()
    scriptTextField.text = configuration.scriptText.orEmpty()
    interpreterOptionsField.text = configuration.interpreterOptions.orEmpty()
    argumentsField.text = configuration.scriptOptions.orEmpty()
    workingDirectoryField.text = configuration.scriptWorkingDirectory.orEmpty()
    val envData = configuration.envData ?: EnvironmentVariablesData.DEFAULT
    environmentVariablesField.data = envData

    selectedOptions.clear()
    if (interpreterOptionsField.text.isNotEmpty()) selectedOptions.add(ShLightRunOption.INTERPRETER_OPTIONS)
    if (argumentsField.text.isNotEmpty()) selectedOptions.add(ShLightRunOption.ARGUMENTS)
    if (envData.envs.isNotEmpty() || !envData.isPassParentEnvs) selectedOptions.add(ShLightRunOption.ENVIRONMENT_VARIABLES)
    storeToggleOption(ShLightRunToggleOption.MULTIPLE_INSTANCES, configuration.isAllowRunningInParallel)
    storeToggleOption(ShLightRunToggleOption.RUN_TOOL_WINDOW, !configuration.isExecuteInTerminal)
    updateOptionVisibility()
  }

  override fun applyEditorTo(configuration: ShRunConfiguration) {
    configuration.isExecuteScriptFile = runKindComboBox.item == RunKind.SCRIPT
    configuration.scriptPath = scriptPathField.text
    configuration.scriptText = scriptTextField.text
    configuration.interpreterOptions = if (isOptionSelected(ShLightRunOption.INTERPRETER_OPTIONS)) interpreterOptionsField.text else ""
    configuration.scriptOptions = if (isOptionSelected(ShLightRunOption.ARGUMENTS)) argumentsField.text else ""
    configuration.scriptWorkingDirectory = workingDirectoryField.text
    configuration.envData =
      if (isOptionSelected(ShLightRunOption.ENVIRONMENT_VARIABLES)) environmentVariablesField.data else EnvironmentVariablesData.DEFAULT
    configuration.isAllowRunningInParallel = isToggleOptionSelected(ShLightRunToggleOption.MULTIPLE_INSTANCES)
    configuration.isExecuteInTerminal = !isToggleOptionSelected(ShLightRunToggleOption.RUN_TOOL_WINDOW)
  }

  /**
   * Returns `true` when the "Modify options" popup can show the item of [option] for the current run kind.
   */
  private fun isOptionAvailable(option: ShLightRunOption): Boolean {
    return when (option) {
      ShLightRunOption.INTERPRETER_OPTIONS, ShLightRunOption.ARGUMENTS -> runKindComboBox.item == RunKind.SCRIPT
      ShLightRunOption.ENVIRONMENT_VARIABLES, ShLightRunOption.BEFORE_LAUNCH -> true
    }
  }

  private fun isOptionSelected(option: ShLightRunOption): Boolean = option in selectedOptions

  /**
   * Shows the row of [option] when [selected] is `true`, and hides it otherwise.
   */
  private fun setOptionSelected(option: ShLightRunOption, selected: Boolean) {
    if (selected) selectedOptions.add(option) else selectedOptions.remove(option)
    updateOptionVisibility()
    fireEditorStateChanged()
  }

  private fun isToggleOptionSelected(option: ShLightRunToggleOption): Boolean = option in selectedToggleOptions

  /**
   * Shows the tag of [option] when [selected] is `true`, and hides it otherwise.
   */
  private fun setToggleOptionSelected(option: ShLightRunToggleOption, selected: Boolean) {
    storeToggleOption(option, selected)
    updateOptionVisibility()
    fireEditorStateChanged()
  }

  override fun createEditor(): JComponent = panel

  // The platform calls this method before resetEditorFrom(ShRunConfiguration).
  override fun resetEditorFrom(s: RunnerAndConfigurationSettingsImpl) {
    storeToggleOption(ShLightRunToggleOption.OPEN_TOOL_WINDOW, s.isActivateToolWindowBeforeRun())
    storeToggleOption(ShLightRunToggleOption.FOCUS_TOOL_WINDOW, s.isFocusToolWindowBeforeRun())
    storeToggleOption(ShLightRunToggleOption.EDIT_SETTINGS, s.isEditBeforeRun())
    updateOptionVisibility()
  }

  override fun applyEditorTo(s: RunnerAndConfigurationSettingsImpl) {
    s.isActivateToolWindowBeforeRun = isToggleOptionSelected(ShLightRunToggleOption.OPEN_TOOL_WINDOW)
    s.isFocusToolWindowBeforeRun = isToggleOptionSelected(ShLightRunToggleOption.FOCUS_TOOL_WINDOW)
    s.isEditBeforeRun = isToggleOptionSelected(ShLightRunToggleOption.EDIT_SETTINGS)
  }

  override fun targetChanged(targetName: String?): Unit = Unit

  override fun isInplaceValidationSupported(): Boolean = false

  private fun createPanel(): DialogPanel = panel {
    separator()
      .bottomGap(BottomGap.SMALL)

    optionRows[ShLightRunOption.BEFORE_LAUNCH] = row {
      label(ExecutionBundle.message("run.configuration.before.run.label"))
        .gap(RightGap.SMALL)
      label(ShBundle.message("sh.run.light.before.launch.no.tasks"))
        .applyToComponent { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
      link(ExecutionBundle.message("run.configuration.before.run.add.task")) {
        // todo not implemented yet
      }
    }
      .bottomGap(BottomGap.SMALL)
    row {
      label(ShBundle.message("sh.run.light.run.group"))
        .bold()
        .applyToComponent {
          putClientProperty(DslComponentProperty.VERTICAL_COMPONENT_GAP, VerticalComponentGap(bottom = false))
        }
      cell(DropDownLink(OptionsBundle.message("settings.editor.modify.options")) { link -> createModifyOptionsPopup(link) })
        .applyToComponent {
          putClientProperty(DslComponentProperty.VERTICAL_COMPONENT_GAP, VerticalComponentGap(bottom = false))
        }
        .align(AlignX.RIGHT)
        .resizableColumn()
    }
    row {
      runKindComboBox = comboBox(RunKind.entries, textListCellRenderer {
        when (it) {
          RunKind.SCRIPT -> ShBundle.message("sh.run.light.script.file")
          RunKind.COMMAND -> ShBundle.message("sh.run.light.command")
          null -> ""
        }
      })
        .accessibleName(ShBundle.message("sh.run.light.run.kind.accessible.name"))
        .onChanged {
          updateRunKindPlaceholder()
          updateOptionVisibility()
        }
        .component
      runKindPlaceholder = placeholder()
        .align(AlignX.FILL)
      updateRunKindPlaceholder()
    }
      .layout(RowLayout.LABEL_ALIGNED)
    optionRows[ShLightRunOption.INTERPRETER_OPTIONS] = row(ShBundle.message("sh.run.interpreter.options")) {
      cell(interpreterOptionsField)
        .align(AlignX.FILL)
    }
    optionRows[ShLightRunOption.ARGUMENTS] = row(ShBundle.message("sh.run.light.arguments")) {
      cell(argumentsField)
        .align(AlignX.FILL)
    }
    row(ShBundle.message("sh.run.working.dir")) {
      workingDirectoryField = textFieldWithBrowseButton(FileChooserDescriptorFactory.createSingleFolderDescriptor()
                                                          .withTitle(ShBundle.message("sh.label.choose.script.working.directory"))
                                                          .withEnvironmentRestricted(true), project)
        .align(AlignX.FILL)
        .applyToComponent { CommonParameterFragments.setMonospaced(textField) }
        .component
    }
      .topGap(TopGap.SMALL)
    optionRows[ShLightRunOption.ENVIRONMENT_VARIABLES] = row(ShBundle.message("sh.run.environment.variables")) {
      cell(environmentVariablesField)
        .align(AlignX.FILL)
        .comment(ExecutionBundle.message("environment.variables.fragment.hint"))
    }
    tagsRow = row {
      cell(createTagsPanel())
        .accessibleName(IdeBundle.message("tag.panel.run.options.accessible.name"))
        .align(AlignX.FILL)
    }
      .topGap(TopGap.SMALL)
  }

  private fun createTagsPanel(): JPanel {
    val tagsPanel = ShTagsPanel()
    val tagTexts = listOf(
      ShLightRunToggleOption.MULTIPLE_INSTANCES to ShBundle.message("sh.run.light.tag.multiple.instances"),
      ShLightRunToggleOption.RUN_TOOL_WINDOW to ShBundle.message("sh.run.light.tag.run.tool.window"),
      ShLightRunToggleOption.OPEN_TOOL_WINDOW to ShBundle.message("sh.run.light.tag.open.tool.window"),
      ShLightRunToggleOption.FOCUS_TOOL_WINDOW to ShBundle.message("sh.run.light.tag.focus.tool.window"),
      ShLightRunToggleOption.EDIT_SETTINGS to ShBundle.message("sh.run.light.tag.edit.settings"),
    )
    for ((option, text) in tagTexts) {
      val tag = TagButton(text) { setToggleOptionSelected(option, false) }
      optionTags[option] = tag
      tagsPanel.add(tag)
    }
    return tagsPanel
  }

  private fun createScriptPathField(): TextFieldWithBrowseButton = TextFieldWithBrowseButton().apply {
    addBrowseFolderListener(project, FileChooserDescriptorFactory.singleFile()
      .withTitle(ShBundle.message("sh.label.choose.shell.script"))
      .withEnvironmentRestricted(true))
    textField.columns = COLUMNS_SHORT
    accessibleContext.accessibleName = ShBundle.message("sh.run.execute.script.file")
    CommonParameterFragments.setMonospaced(textField)
  }

  private fun createScriptTextField(): ExpandableTextField = ExpandableTextField().apply {
    columns = COLUMNS_SHORT
    accessibleContext.accessibleName = ShBundle.message("sh.run.light.command")
    CommonParameterFragments.setMonospaced(this)
  }

  private fun createCommandLineField(placeholder: String): RawCommandLineEditor = RawCommandLineEditor().apply {
    editorField.emptyText.text = placeholder
    TextComponentEmptyText.setupPlaceholderVisibility(editorField)
    CommonParameterFragments.setMonospaced(textField)
  }

  private fun storeToggleOption(option: ShLightRunToggleOption, selected: Boolean) {
    if (selected) selectedToggleOptions.add(option) else selectedToggleOptions.remove(option)
  }

  private fun isOptionShown(option: ShLightRunOption): Boolean = isOptionAvailable(option) && option in selectedOptions

  private fun updateOptionVisibility() {
    for ([option, row] in optionRows) {
      row.visible(isOptionShown(option))
    }
    for ([option, tag] in optionTags) {
      tag.isVisible = option in selectedToggleOptions
    }
    tagsRow.visible(optionTags.keys.any { it in selectedToggleOptions })
  }

  private fun updateRunKindPlaceholder() {
    runKindPlaceholder.component = when (runKindComboBox.item) {
      null, RunKind.SCRIPT -> scriptPathField
      RunKind.COMMAND -> scriptTextField
    }
  }

  // The editor exists only in LIGHT_MONOLITH, which has no frontend and backend split.
  @Suppress("SplitModeApiUsage")
  private fun createModifyOptionsPopup(link: JComponent): JBPopup {
    val group = createModifyOptionsGroup()
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT_FROM_DESCRIPTION, true)
    val popup = JBPopupFactory.getInstance().createActionGroupPopup(IdeBundle.message("popup.title.add.run.options"),
                                                                    group,
                                                                    DataManager.getInstance().getDataContext(link),
                                                                    JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
                                                                    true)
    popup.setHandleAutoSelectionBeforeShow(true)
    return popup
  }

  /**
   * Creates the items of the "Modify options" popup.
   * The action manager does not know these actions, so the keymap settings and "Find Action" do not show them.
   */
  @VisibleForTesting
  internal fun createModifyOptionsGroup(): DefaultActionGroup = DefaultActionGroup(
    Separator.create(ShBundle.message("sh.run.light.options.group.shell")),
    OptionAction(ShLightRunOption.ENVIRONMENT_VARIABLES,
                 ShBundle.messagePointer("sh.run.light.option.environment.variables"),
                 ShBundle.messagePointer("sh.run.light.option.environment.variables.description")),
    OptionAction(ShLightRunOption.INTERPRETER_OPTIONS,
                 ShBundle.messagePointer("sh.run.light.option.interpreter.options"),
                 ShBundle.messagePointer("sh.run.light.option.interpreter.options.description")),
    OptionAction(ShLightRunOption.ARGUMENTS,
                 ShBundle.messagePointer("sh.run.light.option.arguments"),
                 ShBundle.messagePointer("sh.run.light.option.arguments.description")),
    ToggleOptionAction(ShLightRunToggleOption.RUN_TOOL_WINDOW,
                       ShBundle.messagePointer("sh.run.light.option.run.tool.window"),
                       ShBundle.messagePointer("sh.run.light.option.run.tool.window.description")),
    Separator.create(ShBundle.message("sh.run.light.options.group.operating.system")),
    ToggleOptionAction(ShLightRunToggleOption.MULTIPLE_INSTANCES,
                       ShBundle.messagePointer("sh.run.light.option.multiple.instances"),
                       ShBundle.messagePointer("sh.run.light.option.multiple.instances.description")),
    Separator.create(ShBundle.message("sh.run.light.options.group.before.launch")),
    OptionAction(ShLightRunOption.BEFORE_LAUNCH,
                 ShBundle.messagePointer("sh.run.light.option.before.launch.task"),
                 ShBundle.messagePointer("sh.run.light.option.before.launch.task.description")),
    ToggleOptionAction(ShLightRunToggleOption.OPEN_TOOL_WINDOW,
                       ShBundle.messagePointer("sh.run.light.option.open.tool.window"),
                       ShBundle.messagePointer("sh.run.light.option.open.tool.window.description")),
    ToggleOptionAction(ShLightRunToggleOption.FOCUS_TOOL_WINDOW,
                       ShBundle.messagePointer("sh.run.light.option.focus.tool.window"),
                       ShBundle.messagePointer("sh.run.light.option.focus.tool.window.description")),
    ToggleOptionAction(ShLightRunToggleOption.EDIT_SETTINGS,
                       ShBundle.messagePointer("sh.run.light.option.edit.settings"),
                       ShBundle.messagePointer("sh.run.light.option.edit.settings.description")),
  )

  /**
   * Shows or hides the row of [option].
   */
  private inner class OptionAction(
    private val option: ShLightRunOption,
    text: Supplier<@Nls String>,
    description: Supplier<@Nls String>,
  ) : DumbAwareToggleAction(text, description, null) {
    override fun update(e: AnActionEvent) {
      super.update(e)
      e.presentation.isEnabledAndVisible = isOptionAvailable(option)
    }

    override fun isSelected(e: AnActionEvent): Boolean = isOptionSelected(option)

    override fun setSelected(e: AnActionEvent, state: Boolean) {
      setOptionSelected(option, state)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  }

  /**
   * Shows or hides the tag of [option].
   */
  private inner class ToggleOptionAction(
    private val option: ShLightRunToggleOption,
    text: Supplier<@Nls String>,
    description: Supplier<@Nls String>,
  ) : DumbAwareToggleAction(text, description, null) {
    override fun isSelected(e: AnActionEvent): Boolean = isToggleOptionSelected(option)

    override fun setSelected(e: AnActionEvent, state: Boolean) {
      setToggleOptionSelected(option, state)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  }
}

private enum class RunKind {
  SCRIPT,
  COMMAND
}

/**
 * Puts the tags of [ShLightRunConfigurationEditor] in lines, and starts a new line when the width ends.
 * It uses the gaps and the accessible role of the tag panel of [com.intellij.execution.ui.FragmentedSettingsBuilder].
 */
private class ShTagsPanel : JPanel(WrapLayout(FlowLayout.LEADING, JBUI.scale(TAG_HGAP), JBUI.scale(TAG_VGAP))) {
  init {
    // The layout puts a horizontal gap before the first tag. The padding aligns the first tag with the labels.
    putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps(left = TAG_HGAP))
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = object : AccessibleJPanel() {
        override fun getAccessibleRole(): AccessibleRole = if (SystemInfoRt.isMac) AccessibleRole.AWT_COMPONENT else AccessibleRole.PANEL
      }
    }
    return accessibleContext
  }
}

/**
 * An item of the "Modify options" popup that shows or hides a row of [ShLightRunConfigurationEditor].
 */
private enum class ShLightRunOption {
  ENVIRONMENT_VARIABLES,
  INTERPRETER_OPTIONS,
  ARGUMENTS,
  BEFORE_LAUNCH
}

/**
 * An item of the "Modify options" popup that shows or hides a tag of [ShLightRunConfigurationEditor].
 */
private enum class ShLightRunToggleOption {
  RUN_TOOL_WINDOW,
  MULTIPLE_INSTANCES,
  OPEN_TOOL_WINDOW,
  FOCUS_TOOL_WINDOW,
  EDIT_SETTINGS
}
