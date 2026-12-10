// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.tables.ui

import com.intellij.codeInsight.hints.ChangeListener
import com.intellij.codeInsight.hints.FactoryInlayHintsCollector
import com.intellij.codeInsight.hints.ImmediateConfigurable
import com.intellij.codeInsight.hints.InlayHintsCollector
import com.intellij.codeInsight.hints.InlayHintsProvider
import com.intellij.codeInsight.hints.InlayHintsRefresher
import com.intellij.codeInsight.hints.InlayHintsSink
import com.intellij.codeInsight.hints.NoSettings
import com.intellij.codeInsight.hints.SettingsKey
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.ImaginaryEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.startOffset
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewConfiguration
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpecSet
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewStateListener
import org.intellij.plugins.markdown.editor.livepreview.computedLivePreviewConfiguration
import org.intellij.plugins.markdown.editor.livepreview.toTableSpec
import org.intellij.plugins.markdown.editor.tables.TableModificationUtils.hasCorrectBorders
import org.intellij.plugins.markdown.editor.tables.TableUtils.calculateActualTextRange
import org.intellij.plugins.markdown.editor.tables.TableUtils.separatorRow
import org.intellij.plugins.markdown.editor.tables.ui.presentation.HorizontalBarPresentation
import org.intellij.plugins.markdown.editor.tables.ui.presentation.VerticalBarPresentation
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTable
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableRow
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableSeparatorRow
import org.intellij.plugins.markdown.lang.supportsMarkdown
import javax.swing.JPanel

class MarkdownTableInlayProvider: InlayHintsProvider<NoSettings>, DumbAware {
  override fun getCollectorFor(file: PsiFile, editor: Editor, settings: NoSettings, sink: InlayHintsSink): InlayHintsCollector? {
    return when {
      editor is ImaginaryEditor -> null
      !areTableInlaysEnabled() -> null
      file.supportsMarkdown() -> Collector(editor)
      else -> null
    }
  }

  private class Collector(editor: Editor): FactoryInlayHintsCollector(editor) {
    override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
      if (editor.getUserData(DISABLE_TABLE_INLAYS) == true) {
        return true
      }
      if (!element.isValid || element !is MarkdownTable) {
        return true
      }
      if (editor.hasTablePictures() && element.toTableSpec(editor) != null) {
        return true
      }
      if (element.hasCorrectBorders()) {
        processTableRows(element, editor, sink)
        val presentation = HorizontalBarPresentation.create(factory, editor, element)
        sink.addBlockElement(element.startOffset, false, true, -1, presentation)
      }
      return true
    }

    private fun processTableRows(table: MarkdownTable, editor: Editor, sink: InlayHintsSink) {
      val regularRows = table.getRows(true)
      val separatorRow = table.separatorRow ?: return
      val rows = regularRows.asSequence() + sequenceOf(separatorRow)
      val tableRangeMarker = editor.document.createRangeMarker(table.textRange)
      for (row in rows) {
        val presentation = VerticalBarPresentation.create(factory, editor, row, tableRangeMarker)
        val startOffset = row.calculateStartOffsetForInlay()
        sink.addInlineElement(startOffset, false, presentation, false)
      }
    }

    private fun PsiElement.calculateStartOffsetForInlay(): Int {
      return when (this) {
        is MarkdownTableSeparatorRow -> calculateActualTextRange().startOffset
        is MarkdownTableRow -> startOffset
        else -> error("This method should not be called on anything other than MarkdownTableRow or MarkdownTableSeparatorRow")
      }
    }
  }

  override fun createSettings() = NoSettings()

  override val name: String
    get() = MarkdownBundle.message("markdown.table.inlay.kind.name")

  override val description: String
    get() = MarkdownBundle.message("markdown.table.inlay.kind.description")

  override val key: SettingsKey<NoSettings>
    get() = settingsKey

  override val previewText: String? = null

  override val isVisibleInSettings: Boolean
    get() = areTableInlaysEnabled()

  override fun createConfigurable(settings: NoSettings): ImmediateConfigurable {
    return object: ImmediateConfigurable {
      override fun createComponent(listener: ChangeListener) = JPanel()
    }
  }

  companion object {
    private val settingsKey = SettingsKey<NoSettings>("MarkdownTableInlayProviderSettingsKey")

    val DISABLE_TABLE_INLAYS = Key<Boolean>("MarkdownDisableTableInlaysKey")

    internal fun areTableInlaysEnabled(): Boolean = RegistryManager.getInstance().`is`("markdown.table.inlays.enabled")

    private fun Editor.hasTablePictures(): Boolean {
      val configuration = computedLivePreviewConfiguration() ?: return false
      return MarkdownLivePreviewConfiguration.TABLES !in configuration.prohibited
    }
  }

  /** Builds the table inlays again when a table picture appears or goes away. */
  internal class LivePreviewListener : MarkdownLivePreviewStateListener {
    override fun stateChanged(editor: Editor, previousSpecSet: MarkdownLivePreviewSpecSet?, specSet: MarkdownLivePreviewSpecSet?) {
      if (areTableInlaysEnabled() && (previousSpecSet.hasTable() || specSet.hasTable())) {
        InlayHintsRefresher.refreshEditor(editor, "Markdown live preview state changed")
      }
    }

    private fun MarkdownLivePreviewSpecSet?.hasTable(): Boolean = this != null && elements.any { it is MarkdownLivePreviewSpec.Table }
  }
}
