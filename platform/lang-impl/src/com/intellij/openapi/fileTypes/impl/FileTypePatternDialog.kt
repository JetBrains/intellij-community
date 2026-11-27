// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileTypes.impl

import com.intellij.lang.LangBundle
import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypesBundle
import com.intellij.openapi.fileTypes.TemplateLanguageFileType
import com.intellij.openapi.ui.ComboBox
import com.intellij.psi.templateLanguages.TemplateDataLanguageMappings
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import javax.swing.JPanel
import javax.swing.JTextField

internal class FileTypePatternDialog(initialPatterns: String?, fileType: FileType, initialTemplateDataLanguage: Language?) {
  lateinit var patternField: JTextField
    private set

  private var languageCombo: ComboBox<Language?>? = null

  val mainPanel: JPanel = panel {
    row(FileTypesBundle.message("filetype.edit.add.pattern.prompt")) {
      patternField = textField()
        .text(initialPatterns ?: "")
        .align(AlignX.FILL)
        .component
    }
    if (fileType is TemplateLanguageFileType) {
      row(LangBundle.message("label.template.data.language")) {
        val languages = listOf(null) + TemplateDataLanguageMappings.getTemplateableLanguages().sortedBy { it.displayName }
        languageCombo = comboBox(languages, listCellRenderer<Language>("") {
          value.associatedFileType?.icon?.let { icon(it) }
          text(value.displayName)
        })
          .applyToComponent {
            isSwingPopup = false
            selectedItem = initialTemplateDataLanguage
          }
          .align(AlignX.FILL)
          .component
      }
    }
  }

  val templateDataLanguage: Language?
    get() = languageCombo?.selectedItem as Language?
}
