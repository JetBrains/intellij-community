// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.PodmanCli
import com.intellij.platform.containerEngine.podman.PodmanConnectionParameters

/**
 * The Podman section: the `podman` CLI and the system connection.
 * The choices come from `podman system connection list`.
 */
internal class PodmanParameterEditor : CliParameterEditor(PODMAN_PROVIDER_ID, KEYS, PodmanCli.DEFAULT_EXECUTABLE) {
  override val automaticText: String get() = ContainerEngineSettingsBundle.message("podman.cli.automatic")
  override val executableLabel: String get() = ContainerEngineSettingsBundle.message("podman.cli.label")
  override val selectorLabel: String get() = ContainerEngineSettingsBundle.message("podman.connection.label")
  override val selectorComment: String get() = ContainerEngineSettingsBundle.message("podman.connection.comment")

  companion object {
    val KEYS: CliParameterKeys = CliParameterKeys(PodmanConnectionParameters.EXECUTABLE_KEY, PodmanConnectionParameters.CONNECTION_KEY)
  }
}
