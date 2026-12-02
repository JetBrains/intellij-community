// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.icons.AllIcons
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.icons.PlatformContainerEngineIcons
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import javax.swing.Icon

/**
 * Returns the icon of the engine provider with the ID [providerId].
 * A provider without its own icon gets the server icon, because other plugins can register providers.
 */
internal fun engineIcon(providerId: String): Icon = when (providerId) {
  DOCKER_PROVIDER_ID.value -> AllIcons.FileTypes.Docker
  PODMAN_PROVIDER_ID.value -> PlatformContainerEngineIcons.Podman
  else -> AllIcons.Webreferences.Server
}
