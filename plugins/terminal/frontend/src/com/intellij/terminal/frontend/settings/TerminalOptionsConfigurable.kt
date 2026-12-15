// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(LowLevelLocalMachineAccess::class)

package com.intellij.terminal.frontend.settings

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.application.options.colors.ColorAndFontOptions
import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.ide.setToolTipText
import com.intellij.ide.ui.search.nonSearchableGroupTitle
import com.intellij.idea.AppMode
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.impl.ui.KeymapPanel
import com.intellij.openapi.observable.properties.AtomicBooleanProperty
import com.intellij.openapi.observable.properties.AtomicProperty
import com.intellij.openapi.options.BoundCompositeSearchableConfigurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.UnnamedConfigurable
import com.intellij.openapi.options.ex.Settings
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.BrowseFolderDescriptor.Companion.withFileToTextConvertor
import com.intellij.openapi.ui.BrowseFolderDescriptor.Companion.withTextToPathConvertor
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.TextComponentAccessor
import com.intellij.openapi.ui.TextComponentAccessors
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.ClearableLazyValue
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.terminal.ANSIColoredConsoleColorsPage
import com.intellij.terminal.TerminalUiSettingsManager
import com.intellij.terminal.frontend.action.TerminalInsertInlineCompletionAction
import com.intellij.terminal.frontend.toolwindow.impl.migration.askForFeedbackIfSwitchedBackToClassicTerminal
import com.intellij.terminal.updateActionShortcut
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.FontComboBox
import com.intellij.ui.TextFieldWithHistoryWithBrowseButton
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.installFileCompletionAndBrowseDialog
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.MutableProperty
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.builder.toNullableProperty
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.layout.ComponentPredicate
import com.intellij.ui.layout.and
import com.intellij.ui.layout.enteredTextSatisfies
import com.intellij.ui.layout.selected
import com.intellij.ui.layout.selectedValueIs
import com.intellij.ui.layout.selectedValueMatches
import com.intellij.util.PathUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.SwingHelper.addHistoryOnExpansion
import com.intellij.util.ui.initOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.ExperimentalTerminalMigration
import org.jetbrains.plugins.terminal.LocalTerminalCustomizer
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.RunCommandUsingIdeUtil
import org.jetbrains.plugins.terminal.TerminalBundle.message
import org.jetbrains.plugins.terminal.TerminalCloudCompletionSettingsProvider
import org.jetbrains.plugins.terminal.TerminalColumnSpacing
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalFontSettingsService
import org.jetbrains.plugins.terminal.TerminalFontSize
import org.jetbrains.plugins.terminal.TerminalLineSpacing
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import org.jetbrains.plugins.terminal.TerminalUtil
import org.jetbrains.plugins.terminal.block.BlockTerminalOptions
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode.ALWAYS
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode.ONLY_PARAMETERS
import org.jetbrains.plugins.terminal.block.prompt.TerminalPromptStyle
import org.jetbrains.plugins.terminal.block.reworked.TerminalCommandCompletion
import org.jetbrains.plugins.terminal.block.ui.TerminalContrastRatio
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder
import org.jetbrains.plugins.terminal.settings.TerminalApplicationTitleShowingMode
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.shellDetection.TerminalShellsDetectionService
import java.awt.Color
import java.awt.Component
import java.awt.event.ActionListener
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.UIManager
import javax.swing.event.DocumentEvent
import javax.swing.plaf.basic.BasicComboBoxEditor

internal class TerminalOptionsConfigurable(private val project: Project) : BoundCompositeSearchableConfigurable<UnnamedConfigurable>(
  displayName = IdeBundle.message("configurable.TerminalOptionsConfigurable.display.name"),
  helpTopic = "reference.settings.terminal",
  _id = TerminalUtil.TERMINAL_CONFIGURABLE_ID
) {
  private val additionalConfigurables: ClearableLazyValue<List<UnnamedConfigurable>> = ClearableLazyValue.create {
    @Suppress("DEPRECATION")
    val old = LocalTerminalCustomizer.EP_NAME.extensionList.mapNotNull { it.getConfigurable(project) }
    val new = TerminalSettingsProvider.EP_NAME.extensionList.mapNotNull { it.createConfigurable(project) }
    new + old
  }

  private val blockTerminalConfigurables: ClearableLazyValue<List<UnnamedConfigurable>> = ClearableLazyValue.create {
    @Suppress("DEPRECATION")
    LocalTerminalCustomizer.EP_NAME.extensionList.mapNotNull { it.getBlockTerminalConfigurable(project) }
  }

  override fun createPanel(): DialogPanel {
    val optionsProvider = TerminalOptionsProvider.instance
    val projectOptionsProvider = TerminalProjectOptionsProvider.getInstance(project)
    val blockTerminalOptions = BlockTerminalOptions.getInstance()
    val startOptionsBinding = StartOptionsBinding(project)

    return panel {
      lateinit var terminalEngineComboBox: ComboBox<TerminalEngine>
      val shellPathField: TextFieldWithHistoryWithBrowseButton = createShellPathField(project)

      panel {
        row {
          val values = if (ExperimentalTerminalMigration.isExpTerminalOptionVisible()
                           // Normally, New Terminal can't be enabled if 'getGenOneTerminalVisibilityValue' is false.
                           // But if it is enabled for some reason (for example, the corresponding registry key was switched manually),
                           // show this option as well to avoid the errors.
                           || optionsProvider.terminalEngine == TerminalEngine.NEW_TERMINAL) {
            listOf(TerminalEngine.REWORKED, TerminalEngine.CLASSIC, TerminalEngine.NEW_TERMINAL)
          }
          else listOf(TerminalEngine.REWORKED, TerminalEngine.CLASSIC)

          val renderer = listCellRenderer<TerminalEngine?> {
            text(value?.presentableName ?: "")
          }

          terminalEngineComboBox = comboBox(values, renderer)
            .label(message("settings.terminal.engine"))
            .bindItem(
              getter = { optionsProvider.terminalEngine },
              setter = {
                val oldEngine = optionsProvider.terminalEngine
                val newEngine = it!!
                optionsProvider.terminalEngine = newEngine
                askForFeedbackIfSwitchedBackToClassicTerminal(project, oldEngine, newEngine)
              }
            )
            .component
        }

        val inlineCompletionSettingsProvider = TerminalCloudCompletionSettingsProvider.getProvider()
        val inlineCompletionAvailable = inlineCompletionSettingsProvider?.isAvailable() == true
        val commandCompletionAvailable = TerminalCommandCompletion.isEnabled(project)
        val completionSettingsVisible = terminalEngineComboBox.selectedValueIs(TerminalEngine.REWORKED)
          .and(shellPathField.shellWithIntegrationSelected(project))
          .and(ComponentPredicate.fromValue(AppMode.isMonolith()))

        group(message("terminal.command.completion.popup")) {
          rowsRange {
            lateinit var completionEnabledCheckBox: JBCheckBox

            row {
              completionEnabledCheckBox = checkBox(message("terminal.command.completion.show"))
                .bindSelected(
                  getter = { optionsProvider.showCompletionPopupAutomatically },
                  setter = { optionsProvider.showCompletionPopupAutomatically = it },
                )
                .component
            }
            indent {
              buttonsGroup {
                row {
                  radioButton(message("terminal.command.completion.show.always"), value = ALWAYS)
                }
                row {
                  radioButton(message("terminal.command.completion.show.parameters"), value = ONLY_PARAMETERS)
                }
              }.bind(optionsProvider::commandCompletionShowingMode)
                .enabledIf(completionEnabledCheckBox.selected)
            }

            actionShortcutComboboxWithEnabledCheckbox(
              labelText = message("terminal.command.completion.shortcut.trigger"),
              presets = listOf(CTRL_SPACE_PRESET, TAB_SHORTCUT_PRESET),
              actionId = "Terminal.CommandCompletion.Invoke"
            )
            row {
              actionShortcutCombobox(
                labelText = message("terminal.command.completion.shortcut.insert"),
                presets = listOf(ENTER_SHORTCUT_PRESET, TAB_SHORTCUT_PRESET),
                actionId = "Terminal.CommandCompletion.InsertSuggestion"
              )
            }
          }

        }.visibleIf(completionSettingsVisible.and(ComponentPredicate.fromValue(commandCompletionAvailable)))

        group(message("terminal.inline.completion")) {
          if (inlineCompletionAvailable) {
            inlineCompletionSettingsProvider.addSettingsRow(this, project)
          }

          row {
            actionShortcutCombobox(
              labelText = message("terminal.inline.completion.shortcut.insert"),
              presets = listOf(
                RIGHT_ARROW_SHORTCUT_PRESET,
                TAB_SHORTCUT_PRESET,
                ENTER_SHORTCUT_PRESET,
                SHIFT_RIGHT_ARROW_SHORTCUT_PRESET,
              ),
              actionId = TerminalInsertInlineCompletionAction.ACTION_ID
            )
          }
        }.visibleIf(completionSettingsVisible.and(ComponentPredicate.fromValue(inlineCompletionAvailable)))

        indent {
          buttonsGroup(title = message("settings.prompt.style")) {
            row {
              radioButton(message("settings.singleLine.prompt"), value = TerminalPromptStyle.SINGLE_LINE)
            }
            row {
              radioButton(message("settings.doubleLine.prompt"), value = TerminalPromptStyle.DOUBLE_LINE)
            }
            row {
              radioButton(message("settings.shell.prompt"), value = TerminalPromptStyle.SHELL)
                .contextHelp(message("settings.shell.prompt.description"))
            }
          }.bind(blockTerminalOptions::promptStyle)

          panel {
            for (configurable in blockTerminalConfigurables.value) {
              appendDslConfigurable(configurable)
            }
          }

        }.visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.NEW_TERMINAL))

      }.visibleIf(newUiPredicate())

      group(nonSearchableGroupTitle(message("settings.terminal.project.settings"))) {
        // The default project gives no folder, and a new project starts in its own folder
        if (!project.isDefault) {
          workingDirectoryField(project, startOptionsBinding)
        }

        row(message("settings.environment.variables")) {
          cell(EnvironmentVariablesTextFieldWithBrowseButton(project))
            .bind(
              componentGet = { component -> component.data },
              componentSet = { component, data -> component.data = data },
              MutableProperty(getter = { projectOptionsProvider.getEnvData() }, setter = { projectOptionsProvider.setEnvData(it) })
            )
            .align(AlignX.FILL)
        }
      }

      group(nonSearchableGroupTitle(message("settings.terminal.font.settings"))) {
        var fontSettings = TerminalFontSettingsService.getInstance().getSettings()
        row(message("settings.font.name")) {
          cell(fontComboBox())
            .bind(
              componentGet = { comboBox -> comboBox.fontName },
              componentSet = {comboBox, value -> comboBox.fontName = value },
              MutableProperty(
                getter = { fontSettings.fontFamily },
                setter = { fontSettings = fontSettings.copy(fontFamily = it) },
              ).toNullableProperty()
            )
          cell(fontComboBox())
            .label(message("settings.fallback.font.name"))
            .bind(
              componentGet = { comboBox -> comboBox.fontName },
              componentSet = {comboBox, value -> comboBox.fontName = value },
              MutableProperty(
                getter = { fontSettings.fallbackFontFamily },
                setter = { fontSettings = fontSettings.copy(fallbackFontFamily = it) },
              ).toNullableProperty()
            )
        }

        row {
          textField()
            .label(message("settings.font.size"))
            .columns(4)
            .bindText(
              getter = { fontSettings.fontSize.toFormattedString() },
              setter = { fontSettings = fontSettings.copy(fontSize = TerminalFontSize.parse(it)) },
            )
          textField()
            .label(message("settings.line.height"))
            .columns(4)
            .bindText(
              getter = { fontSettings.lineSpacing.toFormattedString() },
              setter = { fontSettings = fontSettings.copy(lineSpacing = TerminalLineSpacing.parse(it)) },
            )
          textField()
            .label(message("settings.column.width"))
            .columns(4)
            .bindText(
              getter = { fontSettings.columnSpacing.toFormattedString() },
              setter = { fontSettings = fontSettings.copy(columnSpacing = TerminalColumnSpacing.parse(it)) },
            )
        }

        row {
          cell(ActionLink(message("settings.colors")) { actionEvent ->
            ColorAndFontOptions.selectOrEditColor(
              DataManager.getInstance().getDataContext(actionEvent.source as? Component?),
              if (terminalEngineComboBox.selectedItem == TerminalEngine.REWORKED) {
                ANSIColoredConsoleColorsPage.getSearchableReworkedTerminalName()
              }
              else {
                ANSIColoredConsoleColorsPage.getSearchableClassicTerminalName()
              },
              ANSIColoredConsoleColorsPage.getSearchableName(),
            )
          })
        }.visibleIf(terminalEngineComboBox.selectedValueMatches {
          it == TerminalEngine.REWORKED ||
          it == TerminalEngine.CLASSIC
        })

        onApply {
          TerminalFontSettingsService.getInstance().setSettings(fontSettings)
        }
      }

      group(nonSearchableGroupTitle(message("settings.terminal.application.settings"))) {
        row(message("settings.shell.path")) {
          cell(shellPathField)
            .setupShellField(startOptionsBinding)
            .align(AlignX.FILL)
            .component
        }
        row(message("settings.tab.name")) {
          textField()
            .bindText(optionsProvider::tabName)
            .align(AlignX.FILL)
        }

        applicationTitleSettings(optionsProvider)

        row {
          val enforceContrastCheckbox = checkBox(message("settings.enforce.minimum.contrast.ratio"))
            .bindSelected(optionsProvider::enforceMinContrastRatio)
            .gap(RightGap.SMALL)

          fun parseRatio(text: String): TerminalContrastRatio {
            val float = text.toFloatOrNull()
            return if (float != null) TerminalContrastRatio.ofFloat(float) else TerminalContrastRatio.DEFAULT_VALUE
          }

          textField()
            .columns(4)
            .enabledIf(enforceContrastCheckbox.selected)
            .contextHelp(message("settings.enforce.minimum.contrast.ratio.description"))
            .bindText(
              getter = { optionsProvider.minContrastRatio.toFormattedString() },
              setter = { optionsProvider.minContrastRatio = parseRatio(it) }
            )
        }.visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.REWORKED))
        row {
          checkBox(message("settings.show.separators.between.blocks"))
            .bindSelected(blockTerminalOptions::showSeparatorsBetweenBlocks)
            .visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.REWORKED)
                         .and(shellPathField.shellWithIntegrationSelected(project)))
        }
        row {
          checkBox(message("settings.move.cursor.on.click"))
            .bindSelected(optionsProvider::moveCursorOnClick)
            .visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.REWORKED)
                         .and(shellPathField.shellWithIntegrationSelected(project)))
        }
        row {
          checkBox(message("settings.audible.bell"))
            .bindSelected(optionsProvider::audibleBell)
        }
        row {
          checkBox(message("settings.close.session.when.it.ends"))
            .bindSelected(optionsProvider::closeSessionOnLogout)
        }
        row {
          checkBox(message("settings.open.new.tab.in.current.directory"))
            .bindSelected(optionsProvider::openNewTabInCurrentDirectory)
            .visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.REWORKED))
        }
        row {
          checkBox(message("settings.mouse.reporting"))
            .bindSelected(optionsProvider::mouseReporting)
        }
        actionShortcutComboboxWithEnabledCheckbox(
          labelText = message("settings.move.focus.to.editor.with"),
          presets = listOf(ESCAPE_SHORTCUT_PRESET),
          actionId = "Terminal.SwitchFocusToEditor"
        )
        row {
          checkBox(message("settings.copy.to.clipboard.on.selection"))
            .bindSelected(optionsProvider::copyOnSelection)
            .visible(OS.CURRENT == OS.macOS || OS.CURRENT == OS.Windows)
        }
        row {
          checkBox(message("settings.paste.on.middle.mouse.button.click"))
            .bindSelected(optionsProvider::pasteOnMiddleMouseButton)
        }
        row {
          checkBox(message("settings.override.ide.shortcuts"))
            .bindSelected(optionsProvider::overrideIdeShortcuts)
          cell(ActionLink(message("settings.configure.terminal.keybindings"), ActionListener { e ->
            // A hack: open the Keymap page and select the completion action (it is the first in the list of Terminal actions)
            // Other ways of filtering the Keymap actions tree don't work reliably.
            val dataContext = DataManager.getInstance().getDataContext(e.getSource() as? ActionLink)
            openKeymapPageAndSelectAction(dataContext, "Terminal.CommandCompletion.Invoke")
          }).apply { setToolTipText(HtmlChunk.text(message("settings.keymap.plugins.terminal"))) })
        }
        row {
          checkBox(message("settings.shell.integration"))
            .bindSelected(optionsProvider::shellIntegration)
        }
        row {
          checkBox(message("settings.highlight.hyperlinks"))
            .bindSelected(optionsProvider::highlightHyperlinks)
        }
        row {
          checkBox(message("settings.use.option.as.meta.key.label"))
            .bindSelected(optionsProvider::useOptionAsMetaKey)
            .visible(OS.CURRENT == OS.macOS)
        }
        row {
          checkBox(message("settings.terminal.smart.command.handling"))
            .bindSelected(RunCommandUsingIdeUtil::isEnabled)
            .visibleIf(terminalEngineComboBox.selectedValueIs(TerminalEngine.CLASSIC)
                         .and(ComponentPredicate.fromValue(RunCommandUsingIdeUtil.isVisible)))
        }
        panel {
          for (configurable in additionalConfigurables.value) {
            appendDslConfigurable(configurable)
          }
        }
        row(message("settings.cursor.shape.label")) {
          comboBox(
            items = TerminalUiSettingsManager.CursorShape.entries,
            renderer = textListCellRenderer { it?.text },
          ).bindItem(optionsProvider::cursorShape.toNullableProperty())
        }.layout(RowLayout.INDEPENDENT)
      }

      onReset { startOptionsBinding.reset() }
      onIsModified { startOptionsBinding.isModified() }
      onApply { startOptionsBinding.apply() }
    }.also { startOptionsBinding.loadOnShow(it) }
  }

  override fun createConfigurables(): List<UnnamedConfigurable> {
    return additionalConfigurables.value + blockTerminalConfigurables.value
  }

  override fun disposeUIResources() {
    super.disposeUIResources()
    additionalConfigurables.drop()
    blockTerminalConfigurables.drop()
  }

  private fun createShellPathField(project: Project): TextFieldWithHistoryWithBrowseButton {
    val component = TextFieldWithHistoryWithBrowseButton()
    val textFieldWithHistory = component.childComponent
    textFieldWithHistory.setHistorySize(-1)
    textFieldWithHistory.setMinimumAndPreferredWidth(0)
    addHistoryOnExpansion(textFieldWithHistory) {
      runWithModalProgressBlocking(project, "") {
        detectAvailableShellCommandLines(project)
      }
    }
    component.childComponent.setEditor(object : BasicComboBoxEditor() {
      override fun createEditorComponent(): JTextField = JBTextField().also {
        it.border = JBUI.Borders.empty()
      }
    })

    // Install browse dialog asynchronously because EEL root path calculation is an IO operation
    // that shouldn't be executed on the UI thread
    component.initOnShow("Terminal shell path field") {
      val fileChooserDescriptor = withContext(Dispatchers.IO) {
        val eelDescriptor = project.getEelDescriptor()
        FileChooserDescriptorFactory
          .singleFile()
          .withDescription(message("settings.terminal.shell.executable.path.browseFolder.description"))
          .withEelRoot(eelDescriptor)  // Requires BGT
          .withFileToTextConvertor { virtualFile ->
            // We assume that shell path is relative to the EEL root (without `\\wsl.localhost\<name>\` prefix and so on)
            @Suppress("HardCodedStringLiteral")
            virtualFile.toNioPath().asEelPath().toString()
          }
          .withTextToPathConvertor { text ->
            val eelPath = try {
              EelPath.parse(text, eelDescriptor)
            }
            catch (_: EelPathException) {
              null
            }
            @Suppress("HardCodedStringLiteral")
            eelPath?.asNioPath()?.toString() ?: text
          }
      }

      installFileCompletionAndBrowseDialog(
        project = project,
        component = component,
        textField = component.childComponent.textEditor,
        fileChooserDescriptor = fileChooserDescriptor,
        textComponentAccessor = TextComponentAccessors.TEXT_FIELD_WITH_HISTORY_WHOLE_TEXT,
        fileChosen = null
      )
    }

    return component
  }

  private suspend fun detectAvailableShellCommandLines(project: Project): List<String> {
    return TerminalShellsDetectionService.detectShells(project)
      .environments
      .flatMap { it.shells }
      .map { shellInfo ->
        val filteredOptions = shellInfo.options.filter {
          // Do not show login and interactive options in the UI.
          // They anyway will be substituted implicitly in the shell starting logic.
          // So, there is no need to specify them in the settings.
          it != LocalTerminalStartCommandBuilder.INTERACTIVE_CLI_OPTION && !LocalTerminalDirectRunner.LOGIN_CLI_OPTIONS.contains(it)
        }
        val shellCommand = (listOf(shellInfo.path) + filteredOptions)
        ParametersListUtil.join(shellCommand)
      }
  }
}

private fun Panel.workingDirectoryField(project: Project, startOptionsBinding: StartOptionsBinding) {
  row(message("settings.start.directory")) {
    val component = TextFieldWithBrowseButton().also {
      it.isOpaque = false
      it.textField.isOpaque = false
    }
    startOptionsBinding.startingDirectoryField = component.textField

    cell(component)
      .align(AlignX.FILL)

    // Install browse dialog asynchronously because EEL root path calculation is an IO operation
    // that shouldn't be executed on the UI thread
    component.initOnShow("Terminal working directory field") {
      val fileChooserDescriptor = withContext(Dispatchers.IO) {
        FileChooserDescriptorFactory
          .singleDir()
          .withDescription(message("settings.start.directory.browseFolder.description"))
          .withEelRoot(project.getEelDescriptor())  // requires BGT
      }

      installFileCompletionAndBrowseDialog(
        project = project,
        component = component,
        textField = component.textField,
        fileChooserDescriptor = fileChooserDescriptor,
        textComponentAccessor = TextComponentAccessor.TEXT_FIELD_WHOLE_TEXT,
        fileChosen = null
      )
    }
  }
}

/**
 * Required for the RemDev scenario: we need to prohibit selecting paths from the local frontend machine.
 * In RemDev, the terminal process is supposed to be started only on the backend,
 * so all file paths suggested in the File Chooser should be restricted to the remote environment.
 */
@RequiresReadLockAbsence
@RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
private fun FileChooserDescriptor.withEelRoot(eelDescriptor: EelDescriptor): FileChooserDescriptor {
  if (!IdeProductMode.isFrontend) {
    return this
  }
  return if (eelDescriptor is EelPathBoundDescriptor) {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(eelDescriptor.rootPath)
    if (root != null) withRoots(root) else this
  }
  else this
}

private fun Panel.applicationTitleSettings(options: TerminalOptionsProvider) {
  lateinit var appTitleEnabledCheckbox: JBCheckBox

  row {
    appTitleEnabledCheckbox = checkBox(message("settings.show.application.title"))
      .bindSelected(options::showApplicationTitle)
      .component
  }
  indent {
    buttonsGroup {
      row {
        radioButton(
          message("settings.show.application.title.command.running"),
          TerminalApplicationTitleShowingMode.WHEN_COMMAND_RUNNING
        )
      }
      row {
        radioButton(
          message("settings.show.application.title.always"),
          TerminalApplicationTitleShowingMode.ALWAYS
        )
      }
    }.bind(options::applicationTitleShowingMode)
      .enabledIf(appTitleEnabledCheckbox.selected)
  }
}

/** Shows [defaultValue] in a gray color, and in the empty text of the field. */
private fun JTextField.showDefaultValue(defaultValue: String?) {
  if (defaultValue.isNullOrEmpty()) return
  val updateForeground = {
    foreground = if (text == defaultValue) getDefaultValueColor() else getChangedValueColor()
  }
  document.addDocumentListener(object : DocumentAdapter() {
    override fun textChanged(e: DocumentEvent) = updateForeground()
  })
  updateForeground()
  if (this is JBTextField) {
    emptyText.text = defaultValue
  }
}

private fun Cell<TextFieldWithHistoryWithBrowseButton>.setupShellField(startOptionsBinding: StartOptionsBinding): Cell<TextFieldWithHistoryWithBrowseButton> = apply {
  val textEditor: JTextField = component.childComponent.textEditor
  if (textEditor is JBTextField) {
    textEditor.emptyText.text = message("settings.shell.path.detecting.default")
  }
  startOptionsBinding.shellField = textEditor
}

/**
 * Binds the Start directory field and the shell field to [TerminalWorkspaceOptionsProvider]. It reads the values in the
 * background when the page shows, and the fields stay empty until then. It writes both values at once, because the
 * Start directory decides where the shell command line is stored. A field that shows the default value stores `null`.
 * Use it on the EDT.
 */
private class StartOptionsBinding(private val project: Project) {
  private val options = TerminalWorkspaceOptionsProvider.getInstance(project)

  /** `null` when the page shows no Start directory. */
  var startingDirectoryField: JTextField? = null
  lateinit var shellField: JTextField

  /** The texts that the fields show for the stored values, or `null` before they come. */
  private var stored: StoredTexts? = null

  private data class StoredTexts(
    val startingDirectory: String,
    val defaultStartingDirectory: String,
    val shellCommandLine: String,
    val defaultShellCommandLine: String?,
  )

  fun loadOnShow(component: JComponent) {
    component.initOnShow("Terminal start options") {
      val texts = withContext(Dispatchers.Default) { loadStoredTexts() }
      if (shellField is JBTextField) {
        (shellField as JBTextField).emptyText.clear()
      }
      stored = texts
      reset()
      startingDirectoryField?.showDefaultValue(texts.defaultStartingDirectory)
      shellField.showDefaultValue(texts.defaultShellCommandLine)
    }
  }

  private suspend fun loadStoredTexts(): StoredTexts {
    val defaultStartingDirectory = options.getDefaultStartingDirectory().toString()
    val defaultShellCommandLine = try {
      options.getDefaultShellCommandLine().also { LOG.debug { "Detected default shell path: $it" } }
    }
    catch (e: Exception) {
      currentCoroutineContext().ensureActive()
      // the coroutine is alive => the exception was thrown by `getDefaultShellCommandLine()`
      LOG.warn("Cannot determine default shell path", e)
      null
    }
    return StoredTexts(
      startingDirectory = options.startingDirectory?.toString() ?: defaultStartingDirectory,
      defaultStartingDirectory = defaultStartingDirectory,
      shellCommandLine = options.getShellCommandLine() ?: defaultShellCommandLine.orEmpty(),
      defaultShellCommandLine = defaultShellCommandLine,
    )
  }

  fun reset() {
    val stored = stored ?: return
    startingDirectoryField?.text = stored.startingDirectory
    shellField.text = stored.shellCommandLine
  }

  fun isModified(): Boolean {
    val stored = stored ?: return false
    val startingDirectoryField = startingDirectoryField
    return startingDirectoryField != null && startingDirectoryField.text != stored.startingDirectory ||
           shellField.text != stored.shellCommandLine
  }

  /** A panel-level apply runs on each Apply of the page, so it writes the start options only when a field changed. */
  fun apply() {
    if (!isModified()) return
    val stored = stored ?: return
    val startingDirectoryField = startingDirectoryField
    val startingDirectory = if (startingDirectoryField == null) {
      options.startingDirectory
    }
    else {
      Strings.nullize(startingDirectoryField.text, stored.defaultStartingDirectory)?.let {
        NioFiles.toPath(it) ?: throw ConfigurationException(message("settings.start.directory.invalid", it))
      }
    }
    val shellCommandLine = Strings.nullize(shellField.text, stored.defaultShellCommandLine)
    runWithModalProgressBlocking(project, "") {
      options.updateStartOptions(startingDirectory, shellCommandLine)
    }
    this.stored = stored.copy(startingDirectory = startingDirectoryField?.text ?: stored.startingDirectory,
                              shellCommandLine = shellField.text)
  }
}

private fun newUiPredicate(): ComponentPredicate {
  return if (ExperimentalUI.isNewUI()) {
    ComponentPredicate.TRUE
  }
  else ComponentPredicate.FALSE
}

private fun TextFieldWithHistoryWithBrowseButton.shellWithIntegrationSelected(project: Project): ComponentPredicate {
  return childComponent.textEditor.enteredTextSatisfies { text ->
    isShellWithIntegration(project, text)
  }
}

private fun isShellWithIntegration(project: Project, text: String): Boolean {
  val eelDescriptor = project.getEelDescriptor()
  val command = ParametersListUtil.parse(text, false, eelDescriptor.osFamily != EelOsFamily.Windows)
  val shellPath = command.firstOrNull() ?: return false
  val shellName = PathUtil.getFileName(shellPath)

  return LocalShellIntegrationInjector.supportsBlocksShellIntegration(shellName, eelDescriptor)
}

private fun getDefaultValueColor(): Color {
  return findColorByKey("TextField.inactiveForeground", "nimbusDisabledText")
}

private fun getChangedValueColor(): Color {
  return findColorByKey("TextField.foreground")
}

private fun findColorByKey(vararg colorKeys: String): Color =
  colorKeys.firstNotNullOfOrNull { UIManager.getColor(it) } ?:
  throw IllegalStateException("Can't find color for keys " + colorKeys.contentToString())

private fun fontComboBox(): FontComboBox = FontComboBox().apply {
  setupDefaultRenderer(true, false)
  isMonospacedOnly = true
}

private val LOG = logger<TerminalOptionsConfigurable>()

/**
 * Shows action shortcut configuration UI:
 * <label> <combobox> <change link (if custom shortcut selected)>
 *
 * The combobox is responsible for choosing the shortcut from the provided presets.
 *
 * @param actionId action ID to configure shortcut for.
 * @param presets list of shortcut presets to choose from the combobox.
 */
private fun Row.actionShortcutCombobox(
  @NlsContexts.Label labelText: String,
  presets: List<ShortcutPreset>,
  actionId: String,
) {
  val comboBox = shortcutItemComboBox(presets).label(labelText)
    .bindItem(
      getter = {
        val currentShortcuts = getActionShortcuts(actionId)
        presets.find { currentShortcuts.contains(it.shortcut) }?.let { ShortcutItem.Preset(it) } ?: ShortcutItem.Custom
      },
      setter = { item ->
        if (item is ShortcutItem.Preset) {
          updateActionShortcut(actionId, item.preset.shortcut)
        }
      }
    ).component

  changeActionShortcutLink(actionId)
    .visibleIf(comboBox.selectedValueIs(ShortcutItem.Custom))
}

/**
 * Creates a row with action shortcut configuration UI:
 * <checkbox> <label> <combobox> <change link (if custom shortcut selected)>
 *
 * The combobox is responsible for choosing the shortcut from the provided presets.
 * While checkbox is responsible for enabling/disabling the combobox and removing the shortcut binding from the action.
 *
 * @param actionId action ID to configure shortcut for.
 * @param presets list of shortcut presets to choose from the combobox.
 */
private fun Panel.actionShortcutComboboxWithEnabledCheckbox(
  @NlsContexts.Label labelText: String,
  presets: List<ShortcutPreset>,
  actionId: String,
) {
  val curShortcuts = getActionShortcuts(actionId)
  val initialPreset = if (curShortcuts.isNotEmpty()) {
    presets.find { curShortcuts.contains(it.shortcut) }?.let { ShortcutItem.Preset(it) }
  }
  else ShortcutItem.Preset(presets.first())

  val initialComboboxState = initialPreset ?: ShortcutItem.Custom
  val comboboxProperty = AtomicProperty(initialComboboxState)
  val initialCheckboxState = curShortcuts.isNotEmpty()
  val checkboxProperty = AtomicBooleanProperty(initialCheckboxState)

  fun updateActionShortcut(checkboxChecked: Boolean, shortcutItem: ShortcutItem) {
    if (checkboxChecked) {
      if (shortcutItem is ShortcutItem.Preset) {
        updateActionShortcut(actionId, shortcutItem.preset.shortcut)
      }
    }
    else {
      updateActionShortcut(actionId, null)
    }
  }

  onApply {
    val checkboxChecked = checkboxProperty.get()
    val shortcutItem = comboboxProperty.get()
    if (checkboxChecked != initialCheckboxState || shortcutItem != initialComboboxState) {
      updateActionShortcut(checkboxChecked, shortcutItem)
    }
  }
  onReset {
    checkboxProperty.set(initialCheckboxState)
    comboboxProperty.set(initialComboboxState)
  }
  onIsModified {
    checkboxProperty.get() != initialCheckboxState || comboboxProperty.get() != initialComboboxState
  }

  row {
    val checkbox = checkBox(labelText)
      .gap(RightGap.SMALL)
      .bindSelected(checkboxProperty)
      .component

    val combobox = shortcutItemComboBox(presets).bindItem(comboboxProperty)
      .enabledIf(checkbox.selected)
      .component

    changeActionShortcutLink(actionId)
      .visibleIf(combobox.selectedValueIs(ShortcutItem.Custom))
  }
}

/**
 * A combobox with an item for each of [presets] and the last item for a custom shortcut.
 */
private fun Row.shortcutItemComboBox(presets: List<ShortcutPreset>): Cell<ComboBox<ShortcutItem>> {
  return comboBox(
    items = presets.map { ShortcutItem.Preset(it) } + ShortcutItem.Custom,
    renderer = textListCellRenderer { item ->
      when (item) {
        is ShortcutItem.Preset -> item.preset.text
        is ShortcutItem.Custom -> message("terminal.command.completion.shortcut.custom")
        null -> ""
      }
    }
  )
}

private fun Row.changeActionShortcutLink(actionId: String): Cell<ActionLink> {
  return link(message("terminal.command.completion.shortcut.change")) {
    val dataContext = DataManager.getInstance().getDataContext(it.source as Component)
    openKeymapPageAndSelectAction(dataContext, actionId)
  }
}

private fun openKeymapPageAndSelectAction(dataContext: DataContext, actionId: String) {
  val allSettings = Settings.KEY.getData(dataContext)
  val keymapPanel = allSettings?.find(KeymapPanel::class.java)
  if (keymapPanel != null) {
    allSettings.select(keymapPanel).doWhenDone {
      keymapPanel.selectAction(actionId)
    }
  }
}

private fun getActionShortcuts(actionId: String): List<Shortcut> {
  val keymapManager = KeymapManager.getInstance() ?: return emptyList()
  return keymapManager.activeKeymap.getShortcuts(actionId).toList()
}

private val RIGHT_ARROW_SHORTCUT_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), null),
  "→"
)

private val SHIFT_RIGHT_ARROW_SHORTCUT_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK), null),
  "Shift →"
)

private val TAB_SHORTCUT_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0), null),
  "Tab"
)
private val ENTER_SHORTCUT_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), null),
  "Enter"
)
private val ESCAPE_SHORTCUT_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), null),
  "Escape"
)
private val CTRL_SPACE_PRESET = ShortcutPreset(
  KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, InputEvent.CTRL_DOWN_MASK), null),
  if (OS.CURRENT == OS.macOS) "⌃ Space" else "Ctrl+Space"
)

private data class ShortcutPreset(val shortcut: KeyboardShortcut, val text: String)

private sealed class ShortcutItem {
  data class Preset(val preset: ShortcutPreset) : ShortcutItem()
  object Custom : ShortcutItem()
}
