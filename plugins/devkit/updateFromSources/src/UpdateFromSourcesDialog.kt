// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.updateFromSources

import com.intellij.CommonBundle
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.TextFieldWithHistory
import com.intellij.ui.TextFieldWithHistoryWithBrowseButton
import com.intellij.ui.UIBundle
import com.intellij.ui.components.textFieldWithHistoryWithBrowseButton
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.layout.enteredTextSatisfies
import com.intellij.util.ui.SwingHelper.addHistoryOnExpansion
import org.jetbrains.annotations.ApiStatus
import java.awt.event.ActionEvent
import java.nio.file.Path
import java.nio.file.Paths
import javax.swing.AbstractAction
import javax.swing.Action
import kotlin.io.path.exists
import kotlin.io.path.isWritable

class UpdateFromSourcesDialog(private val project: Project,
                              private val showApplyButton: Boolean) : DialogWrapper(project, true) {
  private lateinit var panel: DialogPanel
  private lateinit var pathField: TextFieldWithHistoryWithBrowseButton
  private lateinit var additionalVmOptionsField: TextFieldWithHistory
  private val state = UpdateFromSourcesSettingsState().apply {
    copyFrom(UpdateFromSourcesSettings.getState())
  }

  init {
    title = DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.title")
    setOKButtonText(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.ok.button"))
    init()
    panel.reset()
  }

  override fun createCenterPanel(): DialogPanel {
    panel = panel {
      val optionsPanel = optionsPanel(project, state)
      pathField = optionsPanel.first
      additionalVmOptionsField = optionsPanel.second
      row {
        checkBox(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.restart.automatically"))
          .bindSelected({ state.restartAutomatically }, { state.restartAutomatically = it })
          .visibleIf(pathField.childComponent.textEditor.enteredTextSatisfies { FileUtil.pathsEqual(it, PathManager.getHomePath()) })
      }
      row {
        checkBox(UIBundle.message("dialog.options.do.not.show"))
          .bindSelected({ !state.showSettings }, { state.showSettings = !it })
          .comment(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.do.not.show.description"))
      }
    }
    return panel
  }

  override fun doValidate(): ValidationInfo? {
    val outputPath = Paths.get(pathField.text)
    val existingParent = generateSequence(outputPath, Path::getParent).firstOrNull { it.exists() }
    if (existingParent == null || !existingParent.isWritable()) {
      return ValidationInfo(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.dialog.message.directory.not.writable", outputPath), pathField.childComponent)
    }
    return null
  }

  override fun doOKAction() {
    applyChanges()
    super.doOKAction()
  }

  override fun createActions(): Array<Action> {
    if (showApplyButton) {
      val applyAction = object : AbstractAction(CommonBundle.getApplyButtonText()) {
        override fun actionPerformed(e: ActionEvent?) {
          applyChanges()
          close(NEXT_USER_EXIT_CODE)
        }
      }
      return arrayOf(okAction, applyAction, cancelAction)
    }
    return super.createActions()
  }

  private fun applyChanges() {
    panel.apply()
    service<UpdateFromSourcesSettings>().loadState(state)
  }
}

@ApiStatus.Internal
fun Panel.optionsPanel(project: Project, state: UpdateFromSourcesSettingsState): Pair<TextFieldWithHistoryWithBrowseButton, TextFieldWithHistory> {
  val pathField = textFieldWithHistoryWithBrowseButton(
    project,
    FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.installation.choose.ide.directory.title")),
    historyProvider = { state.workIdePathsHistory }
  )
  val additionalJvmOptionsField = TextFieldWithHistory().apply {
    setHistorySize(-1)
    setMinimumAndPreferredWidth(0)
    addHistoryOnExpansion(this) { state.additionalVmOptionsHistory }
  }
  row(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.row.ide.installation")) {
    cell(pathField)
      .align(AlignX.FILL)
      .bindText({ state.actualIdePath }, { state.workIdePath = it })
  }
  row {
    cell(additionalJvmOptionsField)
      .label(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.row.additional.vm.options.for.build.scripts"))
      .align(AlignX.FILL)
      .onReset { additionalJvmOptionsField.text = state.additionalVmOptionsForBuildScripts ?: "" }
      .onApply {
        val value = additionalJvmOptionsField.text.trim()
        state.additionalVmOptionsForBuildScripts = value.takeIf { it.isNotEmpty() }
        if (value.isNotEmpty()) {
          state.additionalVmOptionsHistory.remove(value)
          state.additionalVmOptionsHistory.add(0, value)
        }
      }
  }.visible(!isBazelUpdateEnabled())
  row {
    checkBox(DevKitUpdateFromSourcesBundle.message("action.UpdateIdeFromSourcesAction.settings.enabled.plugins.only"))
      .bindSelected({ !state.buildDisabledPlugins }, { state.buildDisabledPlugins = !it })
  }
  return pathField to additionalJvmOptionsField
}
