// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.export

import com.intellij.codeEditor.printing.ExportToHTMLDialog.Companion.addBrowseDirectoryListener
import com.intellij.codeEditor.printing.ExportToHTMLSettings
import com.intellij.codeInspection.InspectionsBundle
import com.intellij.openapi.editor.EditorBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Dimension
import java.awt.Font
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.UIManager

class ExportToHTMLDialog(private val project: Project, private val canBeOpenInBrowser: Boolean) : DialogWrapper(project, true) {

  private var cbOpenInBrowser: JCheckBox? = null
  private val targetDirectoryField = TextFieldWithBrowseButton()

  init {
    setOKButtonText(InspectionsBundle.message("inspection.export.save.button"))
    title = InspectionsBundle.message("inspection.export.dialog.title")
    init()
  }

  override fun createCenterPanel(): JComponent {
    addBrowseDirectoryListener(targetDirectoryField, project)

    return panel {
      row {
        cell(targetDirectoryField)
          .label(EditorBundle.message("export.to.html.output.directory.label"), LabelPosition.TOP)
          .align(AlignX.FILL)
      }

      if (canBeOpenInBrowser) {
        row {
          cbOpenInBrowser = checkBox(InspectionsBundle.message("inspection.export.open.option")).component
        }
      }
    }
  }

  override fun setTitle(title: @NlsContexts.DialogTitle String?) {
    super.setTitle(title)
    updatePreferredFieldWidth()
  }

  fun reset() {
    val exportToHTMLSettings = ExportToHTMLSettings.getInstance(project)
    cbOpenInBrowser?.isSelected = exportToHTMLSettings.OPEN_IN_BROWSER
    targetDirectoryField.text = exportToHTMLSettings.OUTPUT_DIRECTORY
    updatePreferredFieldWidth()
  }

  fun apply() {
    val exportToHTMLSettings = ExportToHTMLSettings.getInstance(project)
    cbOpenInBrowser?.let {
      exportToHTMLSettings.OPEN_IN_BROWSER = it.isSelected
    }
    exportToHTMLSettings.OUTPUT_DIRECTORY = targetDirectoryField.getText()
  }

  override fun getHelpId(): String {
    return "procedures.inspecting.export"
  }

  @TestOnly
  internal fun targetDirectoryFieldPreferredWidth(): Int = targetDirectoryField.preferredSize.width

  private fun updatePreferredFieldWidth() {
    val textFont: Font? = targetDirectoryField.textField.font ?: targetDirectoryField.font
    val titleFont: Font? = UIManager.getFont("Label.font")?.deriveFont(Font.BOLD) ?: textFont?.deriveFont(Font.BOLD)
    targetDirectoryField.preferredSize = null
    val naturalHeight = targetDirectoryField.preferredSize.height
    val width = computePreferredFieldWidth(
      pathText = targetDirectoryField.textField.text,
      dialogTitle = getTitle(),
      textFont = textFont,
      titleFont = titleFont,
    )
    targetDirectoryField.preferredSize = Dimension(width, naturalHeight)
  }

  companion object {
    internal const val MIN_FIELD_WIDTH: Int = 360
    internal const val MAX_FIELD_WIDTH: Int = 800
    internal const val PATH_PADDING: Int = 100
    internal const val TITLE_PADDING: Int = 120

    @VisibleForTesting
    internal fun computePreferredFieldWidth(
      pathText: String?,
      dialogTitle: String?,
      textFont: Font?,
      titleFont: Font?,
      minWidth: Int = JBUI.scale(MIN_FIELD_WIDTH),
      maxWidth: Int = JBUI.scale(MAX_FIELD_WIDTH),
    ): Int {
      val pathWidth = if (!pathText.isNullOrEmpty() && textFont != null) {
        GraphicsUtil.stringWidth(pathText, textFont) + JBUI.scale(PATH_PADDING)
      }
      else {
        0
      }
      val titleWidth = if (!dialogTitle.isNullOrEmpty() && titleFont != null) {
        GraphicsUtil.stringWidth(dialogTitle, titleFont) + JBUI.scale(TITLE_PADDING)
      }
      else {
        0
      }
      return maxOf(pathWidth, titleWidth).coerceIn(minWidth, maxWidth)
    }
  }
}
