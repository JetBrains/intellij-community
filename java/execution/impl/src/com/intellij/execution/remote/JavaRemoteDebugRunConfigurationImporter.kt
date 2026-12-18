/*
 * Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package com.intellij.execution.remote

import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider
import com.intellij.openapi.externalSystem.service.project.settings.RunConfigurationImporter
import com.intellij.openapi.externalSystem.service.project.settings.RunConfigurationModuleNameResolver
import com.intellij.openapi.project.Project

class JavaRemoteDebugRunConfigurationImporter : RunConfigurationImporter {
  override fun process(project: Project, runConfiguration: RunConfiguration, cfg: Map<String, *>, modelsProvider: IdeModifiableModelsProvider) {
    if (runConfiguration !is RemoteConfiguration) {
      throw IllegalArgumentException("Unexpected type of run configuration: ${runConfiguration::class.java}")
    }

    RunConfigurationModuleNameResolver.findModule(modelsProvider, cfg["moduleName"] as? String)?.let {
      runConfiguration.setModule(it)
    }

    with(runConfiguration) {
      isUseSocketTransport = (cfg["transport"] as? String) != "SHARED_MEM"
      isServerMode = (cfg["mode"] as? String) == "LISTEN"
      port = (cfg["port"] as? Number)?.toInt()?.toString()
      host = cfg["host"] as? String
      shmemAddress = cfg["sharedMemoryAddress"] as? String
      isAutoRestart = (cfg["autoRestart"] as? Boolean) ?: false
    }
  }

  override fun canImport(typeName: String): Boolean = typeName == "remote"

  override fun getConfigurationFactory(): ConfigurationFactory =
    ConfigurationTypeUtil.findConfigurationType(
      RemoteConfigurationType::class.java)
      .configurationFactories[0]
}