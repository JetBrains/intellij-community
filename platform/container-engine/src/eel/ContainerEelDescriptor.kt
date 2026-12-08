// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelPathBoundDescriptor
import org.jetbrains.annotations.ApiStatus

/**
 * The Eel descriptor of a container that a container engine runs.
 *
 * Code that serves engine connections reads these properties. It does not parse [rootPathString].
 * The engine path format of [providerId] builds and parses the root path.
 */
@ApiStatus.Internal
interface ContainerEelDescriptor : EelPathBoundDescriptor {
  /** The provider of the engine that runs the container. */
  val providerId: EngineProviderId

  /** The short container ID. It has [ContainerEelPathSyntax.CONTAINER_ID_LENGTH] characters. */
  val containerId: String

  /**
   * The key of the engine connection that the root path names, see [EngineConnectionSelector].
   *
   * The value is null when the root path uses another selector kind, for example a Docker endpoint of the Docker plugin.
   */
  val connectionKey: EngineConnectionKey?

  /** The root path without the inner path. It uses forward slashes. */
  val rootPathString: String
}
