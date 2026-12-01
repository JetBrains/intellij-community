// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.browsers.firefox

import com.intellij.ide.IdeBundle
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.PathUtil
import org.jetbrains.annotations.Nls
import java.io.File
import javax.swing.DefaultComboBoxModel
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

open class FirefoxSettingsConfigurable(private val settings: FirefoxSettings) : Configurable {
  private lateinit var profileCombobox: ComboBox<String>
  private lateinit var profilesIniPathField: TextFieldWithBrowseButton
  private var lastProfilesIniPath: String? = null
  private lateinit var defaultProfilesIniPath: @NlsSafe String
  private var defaultProfile: @NlsSafe String? = null

  private val mainPanel: JPanel = panel {
    row {
      profilesIniPathField = cell(TextFieldWithBrowseButton())
        .label(IdeBundle.message("label.text.path.to.profiles.ini"), LabelPosition.TOP)
        .columns(COLUMNS_LARGE)
        .align(AlignX.FILL)
        .component
    }
    row(IdeBundle.message("label.text.profile")) {
      profileCombobox = comboBox(DefaultComboBoxModel<String>()).component
    }
  }

  init {
    profilesIniPathField.addBrowseFolderListener(null, createProfilesIniChooserDescriptor()
      .withTitle(IdeBundle.message("chooser.title.select.profiles.ini.file")))
    profilesIniPathField.textField.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        updateProfilesList()
      }
    })
  }

  override fun createComponent(): JComponent = mainPanel

  override fun isModified(): Boolean {
    return settings.profile != getConfiguredProfileName() || settings.profilesIniPath != getConfiguredProfileIniPath()
  }

  private fun getConfiguredProfileIniPath(): String? {
    val path = PathUtil.toSystemIndependentName(StringUtil.nullize(profilesIniPathField.text))
    return if (defaultProfilesIniPath == path) null else path
  }

  private fun getConfiguredProfileName(): String? {
    val selected = profileCombobox.selectedItem as String?
    return if (defaultProfile == selected) null else selected
  }

  @Throws(ConfigurationException::class)
  override fun apply() {
    settings.profile = getConfiguredProfileName()
    settings.profilesIniPath = getConfiguredProfileIniPath()
  }

  override fun reset() {
    defaultProfilesIniPath = FirefoxUtil.getDefaultProfileIniPath()?.absolutePath ?: ""

    val path = settings.profilesIniPath
    profilesIniPathField.text = if (path != null) FileUtil.toSystemDependentName(path) else defaultProfilesIniPath
    updateProfilesList()

    profileCombobox.selectedItem = settings.profile ?: defaultProfile
  }

  private fun updateProfilesList() {
    val profilesIniPath = profilesIniPathField.text
    if (lastProfilesIniPath == profilesIniPath) {
      return
    }

    profileCombobox.removeAllItems()
    val profiles = FirefoxUtil.computeProfiles(File(profilesIniPath))
    defaultProfile = FirefoxUtil.getDefaultProfile(profiles)?.name
    for (profile in profiles) {
      profileCombobox.addItem(profile.name)
    }
    if (profiles.isNotEmpty()) {
      profileCombobox.selectedIndex = 0
    }
    lastProfilesIniPath = profilesIniPath
  }

  override fun getDisplayName(): @Nls String = IdeBundle.message("display.name.firefox.settings")

  override fun getHelpTopic(): String? = "reference.settings.ide.settings.web.browsers.edit"

  companion object {
    @JvmStatic
    fun createProfilesIniChooserDescriptor(): FileChooserDescriptor {
      return object : FileChooserDescriptor(true, false, false, false, false, false) {
        override fun isFileSelectable(file: VirtualFile?): Boolean {
          return file != null && file.name == FirefoxUtil.PROFILES_INI_FILE && super.isFileSelectable(file)
        }
      }.withShowHiddenFiles(SystemInfo.isUnix)
    }
  }
}
