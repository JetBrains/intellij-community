// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lsp.ui.frontend

import com.intellij.lsp.ui.frontend.settings.LspIntegrationSettingsImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspBulkIntegrationProvider
import com.intellij.platform.lsp.api.LspIntegrationProvider

internal class ConfigurableLspIntegrationProvider : LspBulkIntegrationProvider {
  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
    val settings = LspIntegrationSettingsImpl.getInstance(project)
    for (configuration in settings.servers) {
      if (!configuration.enabled) {
        continue
      }
      val descriptor = ConfigurableLspClientDescriptor(project, configuration)
      if (descriptor.isSupportedFile(file)) {
        clientStarter.ensureClientStarted(descriptor)
      }
    }
  }
}