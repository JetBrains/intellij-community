// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.rpc

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.project.findProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.startup.TerminalExecOptionsCustomizationRemoteApi
import org.jetbrains.plugins.terminal.startup.TerminalExecOptionsCustomizationRequest
import org.jetbrains.plugins.terminal.startup.TerminalExecOptionsCustomizationResponse
import org.jetbrains.plugins.terminal.startup.customizeShellExecOptions

internal class TerminalExecOptionsCustomizationRemoteApiImpl : TerminalExecOptionsCustomizationRemoteApi {
  override suspend fun customizeExecOptions(request: TerminalExecOptionsCustomizationRequest): TerminalExecOptionsCustomizationResponse {
    val project = request.projectId.findProject()
    val eelDescriptor = if (request.eelDescriptor != null) {
      request.eelDescriptor!!
    }
    else {
      // `request.eelDescriptor` is present only in the monolith.
      // In the RemDev scenario it is null because EelDescriptor is not serializable.
      // The working directory is assumed to be local to the environment where the IDE backend is running.
      val projectDescriptor = project.getEelDescriptor()
      if (projectDescriptor != LocalEelDescriptor) {
        thisLogger().warn("Expected that ${project} is located in the environment of LocalEelDescriptor but was: $projectDescriptor.\n" +
                          "Skipping exec options customization.")
        return TerminalExecOptionsCustomizationResponse(request.shellCommand, request.envVariables)
      }
      LocalEelDescriptor
    }

    val workingDirectoryEelPath = EelPath.parse(request.workingDirectory, eelDescriptor)
    return withContext(Dispatchers.IO) {
      customizeShellExecOptions(
        project = project,
        originalShellCommand = request.shellCommand,
        originalEnvVariables = request.envVariables,
        workingDirectory = workingDirectoryEelPath,
        shellIntegrationAvailable = request.shellIntegrationAvailable,
        eelDescriptor = eelDescriptor
      )
    }
  }
}
