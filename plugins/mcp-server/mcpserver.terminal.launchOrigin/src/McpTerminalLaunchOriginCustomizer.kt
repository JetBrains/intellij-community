// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.terminal.launchOrigin

import com.intellij.mcpserver.McpLaunchOrigin
import com.intellij.openapi.project.Project
import org.jetbrains.plugins.terminal.startup.MutableShellExecOptions
import org.jetbrains.plugins.terminal.startup.ShellExecOptionsCustomizer

/**
 * Marks a shell of the IDE terminal with [McpLaunchOrigin.IDE_TERMINAL].
 * An agent that the user starts in the shell sends the value in the header of each MCP call.
 */
internal class McpTerminalLaunchOriginCustomizer : ShellExecOptionsCustomizer {
  override fun customizeExecOptions(project: Project, shellExecOptions: MutableShellExecOptions) {
    shellExecOptions.setEnvironmentVariable(McpLaunchOrigin.NAME, McpLaunchOrigin.IDE_TERMINAL)
  }
}
