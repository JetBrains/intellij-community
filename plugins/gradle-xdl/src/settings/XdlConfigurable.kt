// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.settings

import com.intellij.gradle.xdl.XdlBundle
import com.intellij.gradle.xdl.lsp.XdlLspIntegrationProvider
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.ui.EditorNotifications
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel

internal class XdlConfigurable(private val project: Project) : BoundSearchableConfigurable(
  XdlBundle.message("xdl.settings.display.name"),
  "settings.gradle.xdl",
) {
  private val settings = XdlSettings.getInstance(project)

  override fun createPanel(): DialogPanel = panel {
    group(XdlBundle.message("xdl.settings.group.toolkit")) {
      row(XdlBundle.message("xdl.settings.toolkit.home")) {
        textFieldWithBrowseButton(
          FileChooserDescriptorFactory.createSingleFolderDescriptor()
            .withTitle(XdlBundle.message("xdl.settings.toolkit.home.chooser")),
        )
          .comment(XdlBundle.message("xdl.settings.toolkit.home.comment"))
          .bindText(settings::toolkitHome)
      }
      row {
        checkBox(XdlBundle.message("xdl.settings.sync.on.import"))
          .comment(XdlBundle.message("xdl.settings.sync.on.import.comment"))
          .bindSelected(settings::syncOnGradleImport)
      }
      row {
        checkBox(XdlBundle.message("xdl.settings.auto.sync"))
          .comment(XdlBundle.message("xdl.settings.auto.sync.comment"))
          .bindSelected(settings::autoSyncOnStale)
      }
    }

    group(XdlBundle.message("xdl.settings.group.highlighting")) {
      row {
        checkBox(XdlBundle.message("xdl.settings.semantic.tokens"))
          .comment(XdlBundle.message("xdl.settings.semantic.tokens.comment"))
          .bindSelected(settings::semanticTokens)
      }
      row {
        checkBox(XdlBundle.message("xdl.settings.eager.diagnostics"))
          .comment(XdlBundle.message("xdl.settings.eager.diagnostics.comment"))
          .bindSelected(settings::eagerDiagnostics)
      }
    }

    group(XdlBundle.message("xdl.settings.group.hints")) {
      row { checkBox(XdlBundle.message("xdl.settings.hint.defaults")).bindSelected(settings::hintDefaults) }
      row { checkBox(XdlBundle.message("xdl.settings.hint.refinements")).bindSelected(settings::hintRefinements) }
      row { checkBox(XdlBundle.message("xdl.settings.hint.branches")).bindSelected(settings::hintBranches) }
      row { checkBox(XdlBundle.message("xdl.settings.hint.extensions")).bindSelected(settings::hintExtensions) }
      row {
        checkBox(XdlBundle.message("xdl.settings.hint.composition"))
          .comment(XdlBundle.message("xdl.settings.hint.composition.comment"))
          .bindSelected(settings::hintComposition)
      }
      row {
        checkBox(XdlBundle.message("xdl.settings.provenance.code.lens"))
          .comment(XdlBundle.message("xdl.settings.provenance.code.lens.comment"))
          .bindSelected(settings::provenanceCodeLens)
      }
      row {
        checkBox(XdlBundle.message("xdl.settings.provenance.document.lens"))
          .comment(XdlBundle.message("xdl.settings.provenance.document.lens.comment"))
          .bindSelected(settings::provenanceDocumentLens)
      }
    }
  }

  /**
   * Every option here is read once, at `initialize`, so a change only takes effect after the server restarts.
   */
  override fun apply() {
    val changed = isModified
    super.apply()
    if (changed && !project.isDefault) {
      LspClientManager.getInstance(project)
        .stopAndRestartClientsIfNeeded(XdlLspIntegrationProvider::class.java)
      // A toolkit-home fix must also clear the toolkit-missing banner, which no listener updates on its own.
      EditorNotifications.getInstance(project).updateAllNotifications()
    }
  }
}
