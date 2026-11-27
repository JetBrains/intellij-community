// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus

/**
 * Provides effective project settings for LSP server integrations.
 *
 * The settings combine provider defaults with project-specific changes.
 */
interface LspIntegrationSettings {

  /**
   * Returns the effective configuration for the server identified by [serverId].
   *
   * The result includes the provider defaults and any project-specific changes.
   * The ID must match the stable ID of a registered [LspIntegrationSettingsProvider].
   */
  fun getPluginConfiguration(serverId: String): LspPluginServerConfiguration

  /**
   * Creates the action that opens the Language Servers settings page with the server of [client] selected.
   * Returns `null` if the page doesn't show this server.
   */
  @ApiStatus.Internal
  fun createOpenSettingsAction(client: LspClient): AnAction? = null

  companion object {
    /** Returns the project settings, or `null` when no settings service is available. */
    @JvmStatic
    fun getInstanceOrNull(project: Project): LspIntegrationSettings? = project.serviceOrNull<LspIntegrationSettings>()
  }
}
