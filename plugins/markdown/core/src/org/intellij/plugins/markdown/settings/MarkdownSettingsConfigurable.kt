// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.settings

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.ide.highlighter.HighlighterFactory
import com.intellij.ide.setToolTipText
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorSettings
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ex.Settings
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.ui.EditorTextField
import com.intellij.ui.IdeUICustomization
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.ButtonsGroup
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.builder.toNullableProperty
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.layout.ValidationInfoBuilder
import com.intellij.ui.layout.selectedValueMatches
import com.intellij.util.application
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.tables.ui.alignment.MarkdownTableAlignmentSettingsListener
import org.intellij.plugins.markdown.extensions.MarkdownBrowserPreviewExtension
import org.intellij.plugins.markdown.extensions.MarkdownConfigurableExtension
import org.intellij.plugins.markdown.extensions.MarkdownExtensionWithDownloadableFiles
import org.intellij.plugins.markdown.extensions.MarkdownExtensionWithExternalFiles
import org.intellij.plugins.markdown.extensions.MarkdownExtensionsUtil
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCommandRunnerPreviewExtension
import org.intellij.plugins.markdown.settings.pandoc.PandocSettingsPanel
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelProvider
import org.intellij.plugins.markdown.ui.preview.PreviewLAFThemeStyles
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import javax.swing.DefaultComboBoxModel
import kotlin.io.path.isDirectory
import kotlin.io.path.notExists

internal class MarkdownSettingsConfigurable(private val project: Project) : BoundSearchableConfigurable(
  MarkdownBundle.message("markdown.settings.name"),
  MarkdownBundle.message("markdown.settings.name"),
  _id = ID
), Configurable.VariableProjectAppLevel {
  override fun isProjectLevel(): Boolean = false

  private val settings
    get() = MarkdownSettings.getInstance()

  private val stylesheetSettings
    get() = MarkdownStylesheetSettings.getInstance(project)

  private var customStylesheetEditor: EditorTextField? = null

  private fun isPreviewAvailable(): Boolean {
    return MarkdownHtmlPanelProvider.hasAvailableProviders()
  }

  private fun previewDependentOptionsBlock(block: () -> Unit) {
    if (isPreviewAvailable()) {
      block.invoke()
    }
  }

  private fun Panel.showPreviewUnavailableWarningIfNeeded() {
    if (!isPreviewAvailable()) {
      row {
        label(MarkdownBundle.message("markdown.settings.no.providers"))
      }
    }
  }

  override fun createPanel(): DialogPanel {
    return panel {
      showPreviewUnavailableWarningIfNeeded()
      previewDependentOptionsBlock {
        lateinit var previewModeComboBox: Cell<ComboBox<MarkdownPreviewMode>>
        row(MarkdownBundle.message("markdown.settings.render.preview.in.label")) {
          previewModeComboBox = comboBox(
            model = DefaultComboBoxModel(MarkdownPreviewMode.entries.toTypedArray()),
            renderer = textListCellRenderer("", ::previewModeText)
          ).bindItem(settings::previewMode.toNullableProperty()).widthGroup(comboBoxWidthGroup)
        }
        val isJcefPreviewSelected = previewModeComboBox.component.selectedValueMatches { mode ->
          when (mode) {
            MarkdownPreviewMode.JCEF -> true
            MarkdownPreviewMode.EDITOR, null -> false
          }
        }
        htmlPanelProvidersRow(MarkdownHtmlPanelProvider.getAvailableProviders())
        row(MarkdownBundle.message("markdown.settings.preview.layout.label")) {
          comboBox(
            model = DefaultComboBoxModel(arrayOf(false, true)),
            renderer = textListCellRenderer("", ::presentSplitLayout)
          ).bindItem(settings::isVerticalSplit.toNullableProperty()).widthGroup(comboBoxWidthGroup)
        }.bottomGap(BottomGap.SMALL).enabledIf(isJcefPreviewSelected)
        row(label = MarkdownBundle.message("markdown.settings.preview.font.size")) {
          previewFontSizeField()
        }
        row {
          checkBox(MarkdownBundle.message("markdown.settings.preview.auto.scroll.checkbox"))
            .bindSelected(settings::isAutoScrollEnabled)
        }.enabledIf(isJcefPreviewSelected)
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.align.table.cells.visually"))
          .bindSelected(
            getter = { settings.alignTableCellsVisually },
            setter = {
              settings.alignTableCellsVisually = it
              MarkdownTableAlignmentSettingsListener.fireChanged()
            }
          )
          .comment(MarkdownBundle.message("markdown.settings.align.table.cells.visually.comment"))
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.enable.injections"))
          .bindSelected(settings::areInjectionsEnabled)
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.show.problems"))
          .bindSelected(settings::showProblemsInCodeBlocks)
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.strip.trailing.spaces"))
          .bindSelected(settings::isStripTrailingSpacesOnSave)
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.group.documents.in.project.tree"))
          .bindSelected(settings::isFileGroupingEnabled)
      }
      row {
        checkBox(MarkdownBundle.message("markdown.settings.commandrunner.text")).apply {
          bindSelected(
            getter = { MarkdownCommandRunnerPreviewExtension.isEnabled() },
            setter = { MarkdownExtensionsSettings.getInstance().extensionsEnabledState[MarkdownCommandRunnerPreviewExtension.EXTENSION_ID] = it }
          )
          onApply { notifyExtensionsChanged() }
        }
      }
      row(MarkdownBundle.message("markdown.settings.commandrunner.directory")) {
        comboBox(
          model = DefaultComboBoxModel(arrayOf(false, true)),
          renderer = textListCellRenderer("") { value: Boolean? ->
            value?.let {
              MarkdownBundle.message(if (it) "markdown.settings.commandrunner.directory.file" else "markdown.settings.commandrunner.directory.project")
            }
          }
        ).bindItem(
          getter = { settings.useFileDirectoryForCommands },
          setter = { settings.useFileDirectoryForCommands = it }
        ).widthGroup(comboBoxWidthGroup)
      }.bottomGap(BottomGap.SMALL)
      extensionsListRow().apply {
        onApply { notifyExtensionsChanged() }
      }
      previewDependentOptionsBlock {
        customCssRow()
      }
      pandocSettingsRow()
      row {
        configureSmartKeysLinkComment()
      }
    }
  }

  private fun Row.configureSmartKeysLinkComment() {
    comment(comment = MarkdownBundle.message("markdown.settings.smart.keys.comment")) {
      DataManager.getInstance().dataContextFromFocusAsync.onSuccess { context ->
        if (context == null) {
          return@onSuccess
        }
        val settings = context.getData(Settings.KEY) ?: return@onSuccess
        settings.select(settings.find(MarkdownSmartKeysConfigurable.ID))
      }
    }
  }

  private fun notifyExtensionsChanged() {
    val publisher = application.messageBus.syncPublisher(MarkdownExtensionsSettings.ChangeListener.TOPIC)
    publisher.extensionsSettingsChanged(fromSettingsDialog = true)
  }

  private fun Panel.htmlPanelProvidersRow(availableProviders: List<MarkdownHtmlPanelProvider>) {
    // guaranteed by MarkdownSettingsConfigurable.previewDependentOptionsBlock
    require(availableProviders.isNotEmpty())
    if (availableProviders.size == 1) {
      return
    }
    row(MarkdownBundle.message("markdown.settings.preview.providers.label")) {
      val providerInfos = availableProviders.map { it.providerInfo }
      comboBox(model = DefaultComboBoxModel(providerInfos.toTypedArray()))
        .bindItem(settings::previewPanelProviderInfo.toNullableProperty())
        .widthGroup(comboBoxWidthGroup)
    }
  }

  private fun Row.previewFontSizeField(): Cell<ComboBox<Int>> {
    return comboBox(fontSizeOptions).bindItem(
      getter = { settings.fontSize },
      setter = { value ->
        if (value != null) {
          settings.fontSize = value
        }
      }
    ).applyToComponent {
      isEditable = true
    }
  }

  private fun validateCustomStylesheetPath(builder: ValidationInfoBuilder, textField: TextFieldWithBrowseButton): ValidationInfo? {
    val text = textField.text
    val file = runCatching { Path.of(text) }.getOrNull()
    if (file == null || file.notExists() || file.isDirectory()) {
      return builder.error(MarkdownBundle.message("markdown.settings.stylesheet.path.validation.error"))
    }
    if (!runReadActionBlocking { MarkdownSettingsUtil.belongsToTheProject(project, file) }) {
      return builder.error(MarkdownBundle.message("markdown.settings.stylesheet.path.outside.project.error"))
    }
    return null
  }

  private fun Panel.customCssRow() {
    collapsibleGroup(MarkdownBundle.message("markdown.settings.css.title.name")) {
      externalCssPathRow()
      lateinit var editorCheckbox: Cell<JBCheckBox>
      row {
        editorCheckbox = checkBox(MarkdownBundle.message("markdown.settings.custom.css.text.label"))
          .bindSelected(settings::useCustomStylesheetText)
          .applyToComponent {
            addActionListener { setEditorReadonlyState(isReadonly = !isSelected) }
          }
      }
      row {
        val editor = createCustomStylesheetEditor()
        cell(editor.component)
          .align(AlignX.FILL)
          .onApply { settings.customStylesheetText = editor.document.text }
          .onIsModified { settings.customStylesheetText != editor.document.text.takeIf { it.isNotEmpty() } }
          .onReset { resetEditorText(settings.customStylesheetText ?: "") }
        customStylesheetEditor = editor
        setEditorReadonlyState(isReadonly = !editorCheckbox.component.isSelected)
      }
    }
  }

  private fun Panel.externalCssPathRow(): Row {
    return row {
      val externalCssCheckBox = checkBox(MarkdownBundle.message("markdown.settings.external.css.path.label"))
        .bindSelected(stylesheetSettings::useCustomStylesheetPath) {
          if (stylesheetSettings.useCustomStylesheetPath != it) {
            stylesheetSettings.useCustomStylesheetPath = it
          }
        }
        .gap(RightGap.SMALL)
      icon(AllIcons.General.ProjectConfigurable)
        .applyToComponent {
          setToolTipText(HtmlChunk.text(IdeUICustomization.getInstance().projectMessage("configurable.current.project.tooltip")))
        }
        .gap(RightGap.SMALL)
      customCssTextFieldWithBrowserButton()
        .align(AlignX.FILL)
        .enabledIf(externalCssCheckBox.selected)
        .applyIfEnabled()
        .bindText(
          getter = { stylesheetSettings.customStylesheetPath.orEmpty() },
          setter = {
            if (stylesheetSettings.customStylesheetPath.orEmpty() != it) {
              stylesheetSettings.customStylesheetPath = it
            }
          }
        )
    }
  }

  private fun Row.customCssTextFieldWithBrowserButton(): Cell<TextFieldWithBrowseButton> {
    val field = textFieldWithBrowseButton(
      fileChooserDescriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("css").withEnvironmentRestricted(true)
    )
    field.applyToComponent {
      disposable?.let { Disposer.register(it, this@applyToComponent) }
    }
    return field.validationOnInput(::validateCustomStylesheetPath).validationOnApply(::validateCustomStylesheetPath)
  }

  private fun setEditorReadonlyState(isReadonly: Boolean) {
    customStylesheetEditor?.let {
      it.document.setReadOnly(isReadonly)
      it.isEnabled = !isReadonly
    }
  }

  private fun Panel.pandocSettingsRow() {
    collapsibleGroup(MarkdownBundle.message("markdown.settings.pandoc.name")) {
      row {
        cell(PandocSettingsPanel(project))
          .align(AlignX.FILL)
          .apply {
            onApply { component.apply() }
            onIsModified { component.isModified() }
            onReset { component.reset() }
          }
          .applyToComponent {
            disposable?.let { Disposer.register(it, this@applyToComponent) }
          }
      }
    }
  }

  override fun apply() {
    settings.update {
      super.apply()
    }
  }

  override fun disposeUIResources() {
    customStylesheetEditor = null
    super.disposeUIResources()
  }

  private fun Panel.extensionsListRow(): ButtonsGroup? {
    val extensions = MarkdownExtensionsUtil.collectConfigurableExtensions()
    val actualExtensions = when {
      isPreviewAvailable() -> extensions
      else -> extensions.filterNot { it is MarkdownBrowserPreviewExtension.Provider }
    }
    if (actualExtensions.none()) {
      return null
    }
    return buttonsGroup(MarkdownBundle.message("markdown.settings.preview.extensions.name")) {
      for (extension in actualExtensions) {
        createExtensionEntry(extension)
      }
    }
  }

  private fun Panel.createExtensionEntry(extension: MarkdownConfigurableExtension) {
    row {
      val extensionsSettings = MarkdownExtensionsSettings.getInstance()
      val extensionCheckBox = checkBox(text = extension.displayName).bindSelected(
        { extensionsSettings.extensionsEnabledState[extension.id] ?: false },
        { extensionsSettings.extensionsEnabledState[extension.id] = it }
      ).gap(RightGap.SMALL)
      extensionCheckBox.enabled((extension as? MarkdownExtensionWithExternalFiles)?.isAvailable ?: true)
        .contextHelp(extension.description)
      if ((extension as? MarkdownExtensionWithDownloadableFiles)?.isAvailable == false) {
        lateinit var installLink: Cell<ActionLink>
        installLink = link(MarkdownBundle.message("markdown.settings.extension.install.label")) {
          MarkdownSettingsUtil.downloadExtension(
            extension,
            enableAfterDownload = false
          )
          extensionCheckBox.enabled(extension.isAvailable)
          installLink.component.isVisible = !extension.isAvailable
          installLink.component.isEnabled = !extension.isAvailable
        }
      }
    }
  }

  private fun createCustomStylesheetEditor(): EditorTextField {
    val editorFactory = EditorFactory.getInstance()
    val editorDocument = editorFactory.createDocument(settings.customStylesheetText ?: "")
    val cssFileType = FileTypeManager.getInstance().getFileTypeByExtension("css")
    return object : EditorTextField(editorDocument, null, cssFileType, false, false) {
      override fun createEditor(): EditorEx {
        return super.createEditor().also {
          fillEditorSettings(it.settings)
          setEditorHighlighting(it)
        }
      }
    }
  }

  private fun setEditorHighlighting(editor: EditorEx) {
    val cssFileType = FileTypeManager.getInstance().getFileTypeByExtension("css")
    if (cssFileType === UnknownFileType.INSTANCE) {
      return
    }
    val editorHighlighter = HighlighterFactory.createHighlighter(
      cssFileType,
      EditorColorsManager.getInstance().globalScheme,
      null
    )
    editor.highlighter = editorHighlighter
  }

  private fun resetEditorText(cssText: String) {
    customStylesheetEditor?.let { editor ->
      runWriteAction {
        val writable = editor.document.isWritable
        editor.document.setReadOnly(false)
        editor.document.setText(cssText)
        editor.document.setReadOnly(!writable)
      }
    }
  }

  private fun fillEditorSettings(editorSettings: EditorSettings) {
    with(editorSettings) {
      isWhitespacesShown = false
      isLineMarkerAreaShown = false
      isIndentGuidesShown = false
      isLineNumbersShown = true
      isFoldingOutlineShown = false
      additionalColumnsCount = 1
      additionalLinesCount = 3
      isUseSoftWraps = false
    }
  }

  companion object {
    const val ID = "Settings.Markdown"
    private const val comboBoxWidthGroup = "Markdown.ComboBoxWidthGroup"

    private fun presentSplitLayout(splitLayout: Boolean): @Nls String {
      return when (splitLayout) {
        false -> MarkdownBundle.message("markdown.settings.preview.layout.horizontal")
        true -> MarkdownBundle.message("markdown.settings.preview.layout.vertical")
      }
    }

    private fun previewModeText(mode: MarkdownPreviewMode): @Nls String {
      return when (mode) {
        MarkdownPreviewMode.JCEF -> MarkdownBundle.message("markdown.settings.render.preview.in.jcef")
        MarkdownPreviewMode.EDITOR -> MarkdownBundle.message("markdown.settings.render.preview.in.editor")
      }
    }

    val fontSizeOptions: List<Int> = PreviewLAFThemeStyles.fontSizeOptions
  }
}
