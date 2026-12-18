// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.debugger

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.remote.RemoteConfiguration
import com.intellij.execution.remote.RemoteConfigurationType
import com.intellij.openapi.externalSystem.debugger.DebuggerBackendExtension
import com.intellij.openapi.externalSystem.debugger.DebuggerBackendExtension.RUNTIME_MODULE_DIR_KEY
import com.intellij.openapi.externalSystem.rt.execution.ForkedDebuggerHelper
import com.intellij.openapi.project.Project
import org.jetbrains.plugins.gradle.service.task.debugger.GradleDebuggerSupport

class GradleJvmDebuggerBackend : DebuggerBackendExtension {

  override fun id() = ID

  override fun debugConfigurationSettings(
    project: Project,
    processName: String,
    processParameters: String,
  ): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val runSettings = runManager.createConfiguration(processName, RemoteConfigurationType::class.java)
    val description = splitParameters(processParameters)

    val configuration = runSettings.configuration as RemoteConfiguration
    configuration.host = "localhost"

    val debuggerPort = description[ForkedDebuggerHelper.DEBUG_SERVER_PORT_KEY]
    val localDebuggerPort = GradleDebuggerSupport.getDebuggeeLocalPort(project, debuggerPort)
    configuration.port = localDebuggerPort
    configuration.isUseSocketTransport = true
    configuration.isServerMode = true
    configuration.putUserData(RUNTIME_MODULE_DIR_KEY, description[ForkedDebuggerHelper.RUNTIME_MODULE_DIR_KEY])
    return runSettings
  }

  companion object {
    const val ID = "Gradle JVM"
  }
}