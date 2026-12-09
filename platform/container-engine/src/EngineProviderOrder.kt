// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.jetbrains.annotations.ApiStatus

/**
 * The providers that come first, in their order. The IDs are the values of `DOCKER_PROVIDER_ID` and `PODMAN_PROVIDER_ID`.
 * This module cannot see the Docker and Podman modules, so a test of the Eel module compares the values.
 */
private val FIRST_PROVIDERS: List<EngineProviderId> = listOf(EngineProviderId("docker"), EngineProviderId("podman"))

/**
 * Returns the providers in the order of the engines: Docker, then Podman, then each other provider by its display name.
 *
 * This function is the one place that defines the order of the engines.
 * The switches, the sections of the lists, the settings page, and "File | Open" take the order from it.
 * The order of the registration of the providers has no effect.
 */
@ApiStatus.Internal
fun List<EngineProvider>.inDisplayOrder(): List<EngineProvider> =
  sortedWith(
    compareBy<EngineProvider> { provider -> FIRST_PROVIDERS.indexOf(provider.id).let { if (it < 0) FIRST_PROVIDERS.size else it } }
      .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
  )
