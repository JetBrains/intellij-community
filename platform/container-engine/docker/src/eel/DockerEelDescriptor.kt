// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelDescriptorWithIsolatedWorkspace
import com.intellij.platform.eel.EelDescriptorWithSshForwardingEnabled
import com.intellij.platform.eel.EelDescriptorWithoutNativeFileChooserSupport
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.NonNls
import java.nio.file.Path

/**
 * Base interface for Docker EEL descriptors.
 * 
 * Provides access to Docker-specific container information and path formatting.
 * Two implementations exist:
 * - [DockerContainerEelDescriptor] for regular Docker containers
 * - [DockerDevcontainerEelDescriptor] for development containers
 *
 * EelDescriptorWithSshForwardingEnabled is set to replicate vscode "forward by default" behavior
 */
@Experimental
sealed interface DockerEelDescriptor : EelDescriptorWithoutNativeFileChooserSupport, EelPathBoundDescriptor, EelDescriptorWithIsolatedWorkspace,
                                       EelDescriptorWithSshForwardingEnabled, ContainerEelDescriptor {
  /** Unique identifier for the container (either regular ID or devcontainer ID) */
  val containerIdentifier: DockerEelPathFormat.ContainerIdentifier

  /** The decoded selector of the root path. */
  @get:Internal
  val selector: DockerEndpointSelector

  /**
   * Docker daemon endpoint URL (e.g., "unix:///var/run/docker.sock" or "tcp://host:2376").
   *
   * The value is null when [selector] holds the key of an engine connection.
   */
  val endpoint: String?

  /** String representation of the root path in Docker path format */
  override val rootPathString: String

  /**
   * Unique identity key for this descriptor, format: `<containerId>@<encodedEndpoint>`.
   *
   * Used by:
   * - `DockerEelMachineResolver` of the Docker plugin for caching machines (descriptor equality is based on this)
   * - `DockerEelMachine.internalName` of the Docker plugin (prefixed with "Docker-" or "Devcontainer-")
   */
  val identityKey: String

  @get:Internal
  override val providerId: EngineProviderId get() = DOCKER_PROVIDER_ID

  @get:Internal
  override val containerId: String get() = containerIdentifier.value

  @get:Internal
  override val connectionKey: EngineConnectionKey?
    get() = when (val current = selector) {
      DockerEndpointSelector.Default, is DockerEndpointSelector.Endpoint -> null
      is DockerEndpointSelector.Connection -> current.key
    }

  override val rootPath: Path get() = Path.of(rootPathString)
  override val osFamily: EelOsFamily get() = EelOsFamily.Posix
}

/**
 * EEL descriptor for regular Docker containers.
 */
@Experimental
class DockerContainerEelDescriptor(path: DockerEelPathFormat.PathRepresentation) : DockerEelDescriptor {
  override val containerIdentifier: DockerEelPathFormat.ContainerIdentifier.Id =
    path.containerIdentifier as DockerEelPathFormat.ContainerIdentifier.Id

  @get:Internal
  override val selector: DockerEndpointSelector = path.selector

  override val endpoint: String? = path.endpoint

  override val name: @NonNls String = "Docker: ${path.containerIdentifier}"

  @get:Internal
  override val rootPathString: String = path.stringRoot

  @get:Internal
  override val identityKey: String = rootPathString.removePrefix(path.prefix)

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as DockerContainerEelDescriptor

    return rootPathString == other.rootPathString
  }

  override fun hashCode(): Int = rootPathString.hashCode()

  override fun toString(): String = "DockerContainerEelDescriptor(rootPathString='$rootPathString')"
}

/**
 * EEL descriptor for development containers (devcontainers).
 */
@Experimental
class DockerDevcontainerEelDescriptor(path: DockerEelPathFormat.PathRepresentation) : DockerEelDescriptor {
  override val containerIdentifier: DockerEelPathFormat.ContainerIdentifier.DevcontainerId =
    path.containerIdentifier as DockerEelPathFormat.ContainerIdentifier.DevcontainerId

  @get:Internal
  override val selector: DockerEndpointSelector = path.selector

  override val endpoint: String? = path.endpoint
  @get:Internal
  override val rootPathString: String = path.stringRoot

  override val name: @NonNls String = "Devcontainer: ${path.containerIdentifier}"

  @get:Internal
  override val identityKey: String = rootPathString.removePrefix(path.prefix)

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as DockerDevcontainerEelDescriptor

    return rootPathString == other.rootPathString
  }

  override fun hashCode(): Int = rootPathString.hashCode()

  override fun toString(): String = "DockerDevcontainerEelDescriptor(rootPathString='$rootPathString')"
}
