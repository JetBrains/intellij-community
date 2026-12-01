// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.DockerCli
import com.intellij.platform.containerEngine.docker.DockerConnectionParameters
import com.intellij.platform.containerEngine.runAndParse
import com.intellij.platform.eel.EelDescriptor

/** The Docker section: the `docker` CLI and the Docker context. The context choices come from `docker context ls`. */
internal class DockerParameterEditor : CliParameterEditor(DOCKER_PROVIDER_ID, KEYS, DockerCli.DEFAULT_EXECUTABLE) {
  override val automaticText: String get() = ContainerEngineSettingsBundle.message("docker.cli.automatic")
  override val executableLabel: String get() = ContainerEngineSettingsBundle.message("docker.cli.label")
  override val selectorLabel: String get() = ContainerEngineSettingsBundle.message("docker.context.label")
  override val selectorComment: String get() = ContainerEngineSettingsBundle.message("docker.context.comment")

  override suspend fun listSelectors(accessEnvironment: EelDescriptor, executable: String): List<String> =
    when (val listed = EelEngineCliLauncher.runAndParse(accessEnvironment, executable, DockerCli.contextListArguments(), DockerCli::parseContexts)) {
      is EngineResult.Success -> listed.value.map { it.name }
      is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer, is EngineResult.Failure -> emptyList()
    }

  companion object {
    val KEYS: CliParameterKeys = CliParameterKeys(DockerConnectionParameters.EXECUTABLE_KEY, DockerConnectionParameters.CONTEXT_KEY)
  }
}
