// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.BeforeRunTaskProvider
import com.intellij.execution.ExecutionBundle
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.ui.BeforeRunComponent
import com.intellij.execution.ui.BeforeRunFragment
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
import com.intellij.ui.components.fields.ExpandableTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.Placeholder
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

private const val NEW_EDITOR_REGISTRY_KEY = "sh.run.configuration.new.editor"

/**
 * The IDs of the before launch task providers that the "Add task" popup offers in a light product mode:
 * "Run Another Configuration", "Launch Web Browser", "Run External Tool" and "Run Remote External Tool".
 */
private val LIGHT_BEFORE_RUN_PROVIDER_IDS = setOf("RunConfigurationTask", "LaunchBrowser.Before.Run", "ToolBeforeRunTask",
                                                  "RemoteToolBeforeRunTask")

/**
 * Edits a [ShRunConfiguration] in a form with the "Modify options" popup.
 * [ShRunConfiguration] uses this editor instead of [ShRunConfigurationEditor] when [isEnabled] returns `true`.
 *
 * The editor shows the script or the command, and the working directory.
 * The "Modify options" popup shows or hides a row of each [ShRunOption] and a tag of each [ShRunToggleOption].
 * A shown tag sets its [ShRunToggleOption] to `true` in the configuration or in its run settings.
 * A row that the popup does not select gives the default value to the configuration.
 * A selected row that the run kind hides keeps its value.
 * The editor selects the "Interpreter path" row for a script file that is not executable.
 * The "Before launch" row edits the before launch tasks of the configuration with a [BeforeRunComponent].
 * In a light product mode, the "Add task" popup offers only the providers that [isBeforeRunTaskProviderOffered] accepts.
 */
@ApiStatus.Internal
class ShRunConfigurationNewEditor(private val project: Project) :
  SettingsEditor<ShRunConfiguration>(), RunnerAndConfigurationAwareSettingsEditor {

  companion object {
    /**
     * Returns `true` when the registry key `sh.run.configuration.new.editor` is on. The product mode has no effect.
     */
    @JvmStatic
    fun isEnabled(): Boolean = RegistryManager.getInstance().`is`(NEW_EDITOR_REGISTRY_KEY)
  }

  private lateinit var runKindComboBox: ComboBox<RunKind>
  private lateinit var runKindPlaceholder: Placeholder
  private val scriptPathField = createScriptPathField()
  private val scriptTextField = createScriptTextField()
  private val scriptText = ShScriptTextField(scriptTextField)
  private val interpreterPathField = createInterpreterPathField()
  private val interpreterOptionsField = createCommandLineField()
  private val scriptOptionsField = createCommandLineField()
  private val environmentVariablesField = EnvironmentVariablesTextFieldWithBrowseButton(project).apply {
    CommonParameterFragments.setMonospaced(textField)
    textField.emptyText.clear()
  }
  private lateinit var workingDirectoryField: TextFieldWithBrowseButton
  private val beforeRunComponent = BeforeRunComponent(this).apply {
    setChangeListener { fireEditorStateChanged() }
    setPopupProviderFilter(::isBeforeRunTaskProviderOffered)
  }
  private val optionRows = EnumMap<ShRunOption, Row>(ShRunOption::class.java)
  private val optionTags = EnumMap<ShRunToggleOption, TagButton>(ShRunToggleOption::class.java)
  private lateinit var tagsRow: Row
  private val selectedOptions = HashSet<ShRunOption>()
  private val selectedToggleOptions = HashSet<ShRunToggleOption>()
  private val panel = createPanel()

  init {
    updateOptionVisibility()
  }

  override fun resetEditorFrom(configuration: ShRunConfiguration) {
    runKindComboBox.item = if (configuration.isExecuteScriptFile) RunKind.SCRIPT else RunKind.COMMAND
    scriptPathField.text = configuration.scriptPath.orEmpty()
    scriptText.text = configuration.scriptText.orEmpty()
    interpreterPathField.text = configuration.interpreterPath.orEmpty()
    interpreterOptionsField.text = configuration.interpreterOptions.orEmpty()
    scriptOptionsField.text = configuration.scriptOptions.orEmpty()
    workingDirectoryField.text = configuration.scriptWorkingDirectory.orEmpty()
    val envData = configuration.envData ?: EnvironmentVariablesData.DEFAULT
    environmentVariablesField.data = envData

    storeOption(ShRunOption.INTERPRETER_PATH, interpreterPathField.text.isNotEmpty())
    storeOption(ShRunOption.INTERPRETER_OPTIONS, interpreterOptionsField.text.isNotEmpty())
    storeOption(ShRunOption.SCRIPT_OPTIONS, scriptOptionsField.text.isNotEmpty())
    storeOption(ShRunOption.ENVIRONMENT_VARIABLES, envData.envs.isNotEmpty() || !envData.isPassParentEnvs)
    storeToggleOption(ShRunToggleOption.MULTIPLE_INSTANCES, configuration.isAllowRunningInParallel)
    storeToggleOption(ShRunToggleOption.RUN_TOOL_WINDOW, !configuration.isExecuteInTerminal)
    updateOptionVisibility()
  }

  override fun applyEditorTo(configuration: ShRunConfiguration) {
    configuration.isExecuteScriptFile = runKindComboBox.item == RunKind.SCRIPT
    configuration.scriptPath = scriptPathField.text
    configuration.scriptText = scriptText.text
    configuration.interpreterPath = if (isOptionSelected(ShRunOption.INTERPRETER_PATH)) interpreterPathField.text else ""
    configuration.interpreterOptions = if (isOptionSelected(ShRunOption.INTERPRETER_OPTIONS)) interpreterOptionsField.text else ""
    configuration.scriptOptions = if (isOptionSelected(ShRunOption.SCRIPT_OPTIONS)) scriptOptionsField.text else ""
    configuration.scriptWorkingDirectory = workingDirectoryField.text
    configuration.envData =
      if (isOptionSelected(ShRunOption.ENVIRONMENT_VARIABLES)) environmentVariablesField.data else EnvironmentVariablesData.DEFAULT
    configuration.isAllowRunningInParallel = isToggleOptionSelected(ShRunToggleOption.MULTIPLE_INSTANCES)
    configuration.isExecuteInTerminal = !isToggleOptionSelected(ShRunToggleOption.RUN_TOOL_WINDOW)
    if (configuration.isInterpreterRequired && !isOptionSelected(ShRunOption.INTERPRETER_PATH)) {
      // The row shows the empty path that the configuration has.
      interpreterPathField.text = ""
      storeOption(ShRunOption.INTERPRETER_PATH, true)
      updateOptionVisibility()
    }
  }

  /**
   * Returns `true` when the "Modify options" popup can show the item of [option] for the current run kind.
   */
  private fun isOptionAvailable(option: ShRunOption): Boolean {
    return when (option) {
      ShRunOption.INTERPRETER_PATH, ShRunOption.INTERPRETER_OPTIONS, ShRunOption.SCRIPT_OPTIONS -> runKindComboBox.item == RunKind.SCRIPT
      ShRunOption.ENVIRONMENT_VARIABLES, ShRunOption.BEFORE_LAUNCH -> true
    }
  }

  private fun isOptionSelected(option: ShRunOption): Boolean = option in selectedOptions

  /**
   * Shows the row of [option] when [selected] is `true`, and hides it otherwise.
   * A shown "Before launch" row opens the "Add task" popup.
   */
  private fun setOptionSelected(option: ShRunOption, selected: Boolean) {
    storeOption(option, selected)
    updateOptionVisibility()
    fireEditorStateChanged()
    if (selected && option == ShRunOption.BEFORE_LAUNCH) {
      showBeforeRunPopup()
    }
  }

  private fun isToggleOptionSelected(option: ShRunToggleOption): Boolean = option in selectedToggleOptions

  /**
   * Shows the tag of [option] when [selected] is `true`, and hides it otherwise.
   */
  private fun setToggleOptionSelected(option: ShRunToggleOption, selected: Boolean) {
    storeToggleOption(option, selected)
    updateOptionVisibility()
    fireEditorStateChanged()
  }

  override fun createEditor(): JComponent = panel

  // The platform calls this method before resetEditorFrom(ShRunConfiguration).
  override fun resetEditorFrom(s: RunnerAndConfigurationSettingsImpl) {
    beforeRunComponent.reset(s)
    storeOption(ShRunOption.BEFORE_LAUNCH, beforeRunComponent.enabledTasks.isNotEmpty())
    storeToggleOption(ShRunToggleOption.OPEN_TOOL_WINDOW, s.isActivateToolWindowBeforeRun())
    storeToggleOption(ShRunToggleOption.FOCUS_TOOL_WINDOW, s.isFocusToolWindowBeforeRun())
    storeToggleOption(ShRunToggleOption.EDIT_SETTINGS, s.isEditBeforeRun())
    updateOptionVisibility()
  }

  override fun applyEditorTo(s: RunnerAndConfigurationSettingsImpl) {
    if (isOptionSelected(ShRunOption.BEFORE_LAUNCH)) {
      beforeRunComponent.apply(s)
    }
    else {
      s.manager.setBeforeRunTasks(s.configuration, emptyList())
    }
    s.isActivateToolWindowBeforeRun = isToggleOptionSelected(ShRunToggleOption.OPEN_TOOL_WINDOW)
    s.isFocusToolWindowBeforeRun = isToggleOptionSelected(ShRunToggleOption.FOCUS_TOOL_WINDOW)
    s.isEditBeforeRun = isToggleOptionSelected(ShRunToggleOption.EDIT_SETTINGS)
  }

  override fun targetChanged(targetName: String?): Unit = Unit

  override fun isInplaceValidationSupported(): Boolean = false

  private fun createPanel(): DialogPanel = panel {
    separator()
      .bottomGap(BottomGap.SMALL)

    optionRows[ShRunOption.BEFORE_LAUNCH] = row {
      label(ExecutionBundle.message("run.configuration.before.run.label"))
        .align(AlignY.TOP)
        .customize(UnscaledGaps(top = BeforeRunFragment.LABEL_TOP_OFFSET, right = IntelliJSpacingConfiguration().horizontalSmallGap))
      cell(beforeRunComponent)
        .align(AlignX.FILL)
    }
      .bottomGap(BottomGap.SMALL)
    row {
      label(ExecutionBundle.message("application.configuration.title.run"))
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
    optionRows[ShRunOption.INTERPRETER_PATH] = row(ShBundle.message("sh.run.interpreter.path")) {
      cell(interpreterPathField)
        .align(AlignX.FILL)
    }
    optionRows[ShRunOption.INTERPRETER_OPTIONS] = row(ShBundle.message("sh.run.interpreter.options")) {
      cell(interpreterOptionsField)
        .align(AlignX.FILL)
    }
    optionRows[ShRunOption.SCRIPT_OPTIONS] = row(ShBundle.message("sh.run.script.options")) {
      cell(scriptOptionsField)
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
    optionRows[ShRunOption.ENVIRONMENT_VARIABLES] = row(ShBundle.message("sh.run.environment.variables")) {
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
    val tagOptions = listOf(
      ShRunToggleOption.MULTIPLE_INSTANCES,
      ShRunToggleOption.RUN_TOOL_WINDOW,
      ShRunToggleOption.OPEN_TOOL_WINDOW,
      ShRunToggleOption.FOCUS_TOOL_WINDOW,
      ShRunToggleOption.EDIT_SETTINGS,
    )
    for (option in tagOptions) {
      val tag = TagButton(option.text.get()) { setToggleOptionSelected(option, false) }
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

  private fun createInterpreterPathField(): TextFieldWithBrowseButton = TextFieldWithBrowseButton().apply {
    addBrowseFolderListener(project, FileChooserDescriptorFactory.singleFile()
      .withTitle(ShBundle.message("sh.label.choose.interpreter"))
      .withEnvironmentRestricted(true))
    CommonParameterFragments.setMonospaced(textField)
  }

  private fun createScriptTextField(): ExpandableTextField = ExpandableTextField().apply {
    columns = COLUMNS_SHORT
    accessibleContext.accessibleName = ShBundle.message("sh.run.light.command")
    CommonParameterFragments.setMonospaced(this)
  }

  private fun createCommandLineField(): RawCommandLineEditor = RawCommandLineEditor().apply {
    CommonParameterFragments.setMonospaced(textField)
  }

  private fun storeOption(option: ShRunOption, selected: Boolean) {
    if (selected) selectedOptions.add(option) else selectedOptions.remove(option)
  }

  private fun storeToggleOption(option: ShRunToggleOption, selected: Boolean) {
    if (selected) selectedToggleOptions.add(option) else selectedToggleOptions.remove(option)
  }

  private fun isOptionShown(option: ShRunOption): Boolean = isOptionAvailable(option) && option in selectedOptions

  private fun updateOptionVisibility() {
    for ([option, row] in optionRows) {
      row.visible(isOptionShown(option))
    }
    for ([option, tag] in optionTags) {
      tag.isVisible = option in selectedToggleOptions
    }
    tagsRow.visible(optionTags.keys.any { it in selectedToggleOptions })
  }

  private fun showBeforeRunPopup() {
    // The popup shows under the "Add" button of the row, so the row needs its bounds first.
    panel.validate()
    beforeRunComponent.showPopup()
  }

  private fun updateRunKindPlaceholder() {
    runKindPlaceholder.component = when (runKindComboBox.item) {
      null, RunKind.SCRIPT -> scriptPathField
      RunKind.COMMAND -> scriptTextField
    }
  }

  @Suppress("SplitModeApiUsage") // The Run/Debug Configurations dialog runs on the backend in Split Mode.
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
    OptionAction(ShRunOption.ENVIRONMENT_VARIABLES,
                 ExecutionBundle.messagePointer("environment.variables.fragment.name"),
                 ExecutionBundle.messagePointer("set.custom.environment.variables.for.the.process")),
    OptionAction(ShRunOption.INTERPRETER_PATH,
                 ShBundle.messagePointer("sh.run.light.option.interpreter.path")),
    OptionAction(ShRunOption.INTERPRETER_OPTIONS,
                 ShBundle.messagePointer("sh.run.light.option.interpreter.options")),
    OptionAction(ShRunOption.SCRIPT_OPTIONS,
                 ShBundle.messagePointer("sh.run.light.option.script.options")),
    ToggleOptionAction(ShRunToggleOption.RUN_TOOL_WINDOW),
    Separator.create(ExecutionBundle.message("group.operating.system")),
    ToggleOptionAction(ShRunToggleOption.MULTIPLE_INSTANCES),
    Separator.create(ExecutionBundle.message("run.configuration.before.run.group")),
    OptionAction(ShRunOption.BEFORE_LAUNCH,
                 ExecutionBundle.messagePointer("run.configuration.before.run.task"),
                 ShBundle.messagePointer("sh.run.light.option.before.launch.task.description")),
    ToggleOptionAction(ShRunToggleOption.OPEN_TOOL_WINDOW),
    ToggleOptionAction(ShRunToggleOption.FOCUS_TOOL_WINDOW),
    ToggleOptionAction(ShRunToggleOption.EDIT_SETTINGS),
  )

  /**
   * Shows or hides the row of [option].
   */
  private inner class OptionAction(
    private val option: ShRunOption,
    text: Supplier<@Nls String>,
    description: Supplier<@Nls String>? = null,
  ) : DumbAwareToggleAction(text, description ?: Supplier { null }, null) {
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
    private val option: ShRunToggleOption,
  ) : DumbAwareToggleAction(option.text, option.description ?: Supplier { null }, null) {
    override fun isSelected(e: AnActionEvent): Boolean = isToggleOptionSelected(option)

    override fun setSelected(e: AnActionEvent, state: Boolean) {
      setToggleOptionSelected(option, state)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  }
}

/**
 * Returns `true` when the "Add task" popup of [ShRunConfigurationNewEditor] offers [provider].
 * In a light product mode, the popup offers only the providers of [LIGHT_BEFORE_RUN_PROVIDER_IDS].
 */
@VisibleForTesting
internal fun isBeforeRunTaskProviderOffered(provider: BeforeRunTaskProvider<*>): Boolean {
  return !IdeProductMode.isLight || provider.id.toString() in LIGHT_BEFORE_RUN_PROVIDER_IDS
}

private enum class RunKind {
  SCRIPT,
  COMMAND
}

/**
 * Puts the tags of [ShRunConfigurationNewEditor] in lines, and starts a new line when the width ends.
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
 * An item of the "Modify options" popup that shows or hides a row of [ShRunConfigurationNewEditor].
 */
private enum class ShRunOption {
  ENVIRONMENT_VARIABLES,
  INTERPRETER_PATH,
  INTERPRETER_OPTIONS,
  SCRIPT_OPTIONS,
  BEFORE_LAUNCH
}

/**
 * An item of the "Modify options" popup that shows or hides a tag of [ShRunConfigurationNewEditor].
 * The item and the tag show [text], and the item shows [description] in the popup.
 */
private enum class ShRunToggleOption(
  private val fullText: Supplier<@Nls String>,
  private val fullDescription: Supplier<@Nls String>? = null,
  private val lightText: Supplier<@Nls String> = fullText,
  private val lightDescription: Supplier<@Nls String>? = fullDescription,
) {
  RUN_TOOL_WINDOW(ShBundle.messagePointer("sh.run.light.option.run.tool.window")),
  MULTIPLE_INSTANCES(ExecutionBundle.messagePointer("run.configuration.allow.running.parallel.tag"),
                     ShBundle.messagePointer("sh.run.light.option.multiple.instances.description")),
  OPEN_TOOL_WINDOW(ExecutionBundle.messagePointer("run.configuration.before.run.open.tool.window"),
                   ShBundle.messagePointer("sh.run.light.option.open.tool.window.description"),
                   ShBundle.messagePointer("sh.run.light.option.open.run.tool.window"),
                   ShBundle.messagePointer("sh.run.light.option.open.run.tool.window.description")),
  FOCUS_TOOL_WINDOW(ExecutionBundle.messagePointer("run.configuration.before.run.focus.tool.window"),
                    ShBundle.messagePointer("sh.run.light.option.focus.tool.window.description"),
                    ShBundle.messagePointer("sh.run.light.option.focus.run.tool.window"),
                    ShBundle.messagePointer("sh.run.light.option.focus.run.tool.window.description")),
  EDIT_SETTINGS(ExecutionBundle.messagePointer("run.configuration.before.run.edit.settings"),
                ShBundle.messagePointer("sh.run.light.option.edit.run.debug.settings.description"),
                ShBundle.messagePointer("sh.run.light.option.edit.settings"),
                ShBundle.messagePointer("sh.run.light.option.edit.settings.description"));

  val text: Supplier<@Nls String>
    get() = if (ShEditConfigurationsDialogCustomizer.isLightRunOnly()) lightText else fullText

  val description: Supplier<@Nls String>?
    get() = if (ShEditConfigurationsDialogCustomizer.isLightRunOnly()) lightDescription else fullDescription
}
