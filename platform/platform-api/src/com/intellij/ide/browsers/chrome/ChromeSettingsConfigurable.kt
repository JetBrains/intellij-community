// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.browsers.chrome

import com.intellij.ide.IdeBundle
import com.intellij.ide.SpecialConfigFiles.CHROME_USER_DATA
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.RawCommandLineEditor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.annotations.Nls
import java.io.File
import java.io.IOException
import javax.swing.JComponent
import javax.swing.JPanel

open class ChromeSettingsConfigurable(private val settings: ChromeSettings) : Configurable {
  private lateinit var useCustomProfileCheckBox: JBCheckBox
  private lateinit var userDataDirField: TextFieldWithBrowseButton
  private lateinit var commandLineOptionsEditor: RawCommandLineEditor
  private val defaultUserDirPath: String = getDefaultUserDataPath()

  private val mainPanel: JPanel = panel {
    row {
      commandLineOptionsEditor = cell(RawCommandLineEditor())
        .label(IdeBundle.message("label.chrome.command.line.options"), LabelPosition.TOP)
        .align(AlignX.FILL)
        .component
    }
    row {
      useCustomProfileCheckBox = checkBox(IdeBundle.message("checkbox.use.custom.user.data.directory.for.chrome")).component
    }
    indent {
      row {
        userDataDirField = cell(TextFieldWithBrowseButton()).columns(COLUMNS_LARGE).align(AlignX.FILL).component
      }
    }
  }

  init {
    userDataDirField.addBrowseFolderListener(null, FileChooserDescriptorFactory.createSingleFolderDescriptor()
      .withTitle(IdeBundle.message("chooser.title.select.user.data.directory"))
      .withDescription(IdeBundle.message("chooser.description.specifies.user.data.directory")))
    useCustomProfileCheckBox.addActionListener { userDataDirField.isEnabled = useCustomProfileCheckBox.isSelected }
    commandLineOptionsEditor.dialogCaption = "Chrome Command Line Options"
  }

  override fun createComponent(): JComponent = mainPanel

  override fun isModified(): Boolean {
    if (useCustomProfileCheckBox.isSelected != settings.isUseCustomProfile
        || commandLineOptionsEditor.text != settings.commandLineOptions.orEmpty()) {
      return true
    }

    val configuredPath = getConfiguredUserDataDirPath()
    val storedPath = settings.userDataDirectoryPath
    if (defaultUserDirPath == configuredPath && storedPath == null) return false
    return configuredPath != storedPath
  }

  private fun getConfiguredUserDataDirPath(): String = FileUtil.toSystemIndependentName(userDataDirField.text)

  @Throws(ConfigurationException::class)
  override fun apply() {
    settings.commandLineOptions = commandLineOptionsEditor.text
    settings.isUseCustomProfile = useCustomProfileCheckBox.isSelected
    settings.userDataDirectoryPath = getConfiguredUserDataDirPath()
  }

  override fun reset() {
    commandLineOptionsEditor.text = settings.commandLineOptions
    useCustomProfileCheckBox.isSelected = settings.isUseCustomProfile
    userDataDirField.isEnabled = settings.isUseCustomProfile
    userDataDirField.text = FileUtil.toSystemDependentName(settings.userDataDirectoryPath ?: defaultUserDirPath)
  }

  open fun enableRecommendedOptions() {
    if (!useCustomProfileCheckBox.isSelected) {
      useCustomProfileCheckBox.doClick(0)
    }
  }

  override fun getDisplayName(): @Nls String = IdeBundle.message("configurable.ChromeSettingsConfigurable.display.name")

  override fun getHelpTopic(): String = "reference.settings.ide.settings.web.browsers.edit"

  companion object {
    @JvmStatic
    fun getDefaultUserDataPath(): String {
      val dir = File(PathManager.getConfigPath(), CHROME_USER_DATA)
      return try {
        FileUtil.toSystemIndependentName(dir.canonicalPath)
      }
      catch (_: IOException) {
        FileUtil.toSystemIndependentName(dir.absolutePath)
      }
    }
  }
}
