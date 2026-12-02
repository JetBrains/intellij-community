// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.DockerCli
import com.intellij.platform.containerEngine.docker.DockerConnectionParameters

/** The Docker section: the `docker` CLI and the Docker context. The context choices come from `docker context ls`. */
internal class DockerParameterEditor : CliParameterEditor(DOCKER_PROVIDER_ID, KEYS, DockerCli.DEFAULT_EXECUTABLE) {
  override val automaticText: String get() = ContainerEngineSettingsBundle.message("docker.cli.automatic")
  override val executableLabel: String get() = ContainerEngineSettingsBundle.message("docker.cli.label")
  override val selectorLabel: String get() = ContainerEngineSettingsBundle.message("docker.context.label")
  override val selectorComment: String get() = ContainerEngineSettingsBundle.message("docker.context.comment")

  companion object {
    val KEYS: CliParameterKeys = CliParameterKeys(DockerConnectionParameters.EXECUTABLE_KEY, DockerConnectionParameters.CONTEXT_KEY)
  }
}
