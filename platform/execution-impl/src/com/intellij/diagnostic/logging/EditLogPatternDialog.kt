// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic.logging

import com.intellij.diagnostic.DiagnosticBundle
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextComponentAccessor
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.UIBundle
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

@ApiStatus.Internal
class EditLogPatternDialog(private val project: Project?) : DialogWrapper(project, true) {
  private lateinit var nameField: JBTextField
  private lateinit var filePattern: TextFieldWithBrowseButton
  private lateinit var showAllFilesCheckBox: JBCheckBox

  @Deprecated("Use EditLogPatternDialog(Project) to provide project context for the file chooser")
  constructor() : this(null)

  init {
    title = DiagnosticBundle.message("log.monitor.edit.aliases.title")
    init()
  }

  fun init(name: @NlsSafe String?, pattern: @NlsSafe String?, showAll: Boolean) {
    nameField.text = name
    filePattern.text = pattern ?: ""
    showAllFilesCheckBox.isSelected = showAll
    isOKActionEnabled = !pattern.isNullOrEmpty()
  }

  override fun createCenterPanel(): JComponent {
    val panel = panel {
      row(DiagnosticBundle.message("log.monitor.edit.aliases.name")) {
        nameField = textField()
          .align(AlignX.FILL)
          .component
      }
      row(DiagnosticBundle.message("log.monitor.edit.aliases.location")) {
        filePattern = cell(TextFieldWithBrowseButton())
          .align(AlignX.FILL)
          .component
      }
      row("") {
        showAllFilesCheckBox = checkBox(DiagnosticBundle.message("log.monitor.edit.aliases.show.all.checkbox.title"))
          .component
      }
    }
    val descriptor = FileChooserDescriptorFactory.createSingleFileOrFolderDescriptor()
      .withTitle(UIBundle.message("file.chooser.default.title"))
      .withEnvironmentRestricted(true)
    filePattern.addBrowseFolderListener(project, descriptor, TextComponentAccessor.TEXT_FIELD_WHOLE_TEXT)
    filePattern.textField.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        isOKActionEnabled = filePattern.text.isNotEmpty()
      }
    })
    return panel
  }

  override fun getPreferredFocusedComponent(): JComponent = nameField

  val isShowAllFiles: Boolean
    get() = showAllFilesCheckBox.isSelected

  val name: String
    get() = nameField.text.ifEmpty { filePattern.text }

  val logPattern: String
    get() = filePattern.text

  override fun getHelpId(): String = "reference.run.configuration.edit.logfile.aliases"
}
