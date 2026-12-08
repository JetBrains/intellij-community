// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.eel.DockerContainerEelDescriptor
import com.intellij.platform.containerEngine.docker.eel.DockerDevcontainerEelDescriptor
import com.intellij.platform.containerEngine.docker.eel.DockerEelDescriptor
import com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormat
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointSelector
import com.intellij.platform.containerEngine.docker.eel.toEelDescriptor
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.eel.PodmanEelDescriptor
import com.intellij.platform.containerEngine.podman.eel.PodmanEelPathFormat
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.ApiStatus
import java.net.URI

/**
 * The container roots that this module serves: a root path that holds the key of an engine connection.
 *
 * - Docker: `/$docker.ij/<short ID>@c~<connection key>`, see [DockerEndpointSelector.Connection].
 * - Podman: `/$podman.ij/<short ID>@c~<connection key>`.
 *
 * On Windows, the roots have the UNC form `//docker.ij/` and `//podman.ij/`.
 * The Docker plugin serves the other Docker roots: the empty selector, an endpoint selector, and each Dev Container root.
 * The functions do no I/O.
 */
@ApiStatus.Internal
object ContainerEelRoots {
  /**
   * Returns the descriptor of the container [containerId] of the engine with the key [connectionKey] of [providerId].
   *
   * @param containerId the full or the short container ID. The root path holds its first [ContainerEelPathSyntax.CONTAINER_ID_LENGTH] characters.
   * @return null when this module does not know [providerId] or [containerId] is not a valid container ID.
   */
  fun descriptorOf(providerId: EngineProviderId, containerId: String, connectionKey: EngineConnectionKey): ContainerEelDescriptor? {
    val shortId = containerId.take(ContainerEelPathSyntax.CONTAINER_ID_LENGTH)
    return try {
      when (providerId) {
        DOCKER_PROVIDER_ID -> DockerEelPathFormat.Standard()
          .buildRootPath(DockerEelPathFormat.ContainerIdentifier.Id(shortId), DockerEndpointSelector.Connection(connectionKey))
          .toEelDescriptor()
        PODMAN_PROVIDER_ID -> PodmanEelDescriptor(PodmanEelPathFormat().buildRootPath(shortId, connectionKey))
        else -> null
      }
    }
    catch (_: IllegalArgumentException) {
      null
    }
  }

  /**
   * Returns [descriptor] when this module serves it, else null.
   *
   * This module serves a Docker container descriptor with a [DockerEndpointSelector.Connection] selector and each Podman descriptor.
   * It does not serve a Dev Container descriptor, also with a connection selector.
   */
  fun servedDescriptorOrNull(descriptor: EelDescriptor): ContainerEelDescriptor? =
    when (descriptor) {
      is DockerEelDescriptor -> when (descriptor) {
        is DockerContainerEelDescriptor -> when (descriptor.selector) {
          DockerEndpointSelector.Default, is DockerEndpointSelector.Endpoint -> null
          is DockerEndpointSelector.Connection -> descriptor
        }
        is DockerDevcontainerEelDescriptor -> null
      }
      is PodmanEelDescriptor -> descriptor
      else -> null
    }

  /**
   * Returns the descriptor of the root of [sanitizedPath] when this module serves that root, else null.
   *
   * @param sanitizedPath a path with `/` as the separator.
   */
  fun descriptorOfPath(sanitizedPath: String): ContainerEelDescriptor? = descriptorOfPath(sanitizedPath, ContainerEelPathSyntax.IS_WINDOWS)

  internal fun descriptorOfPath(sanitizedPath: String, isWindows: Boolean): ContainerEelDescriptor? {
    if (!hasContainerPrefix(sanitizedPath)) return null
    DockerEelPathFormat.Standard(isWindows).parse(sanitizedPath)?.let { path ->
      return when (path.selector) {
        DockerEndpointSelector.Default, is DockerEndpointSelector.Endpoint -> null
        is DockerEndpointSelector.Connection -> path.toEelDescriptor()
      }
    }
    return PodmanEelPathFormat(isWindows).parse(sanitizedPath)?.let(::PodmanEelDescriptor)
  }

  /**
   * Returns true when [sanitizedPath] starts with the prefix of a Docker or a Podman root, in the Unix or the Windows form.
   *
   * The check uses only string constants, so it loads no class. The rest of the path can still be invalid.
   */
  internal fun hasContainerPrefix(sanitizedPath: String): Boolean =
    sanitizedPath.startsWith(DOCKER_UNIX_PREFIX) || sanitizedPath.startsWith(PODMAN_UNIX_PREFIX) ||
    sanitizedPath.startsWith(DOCKER_WINDOWS_PREFIX) || sanitizedPath.startsWith(PODMAN_WINDOWS_PREFIX)

  /**
   * The internal name of the machine of [descriptor]: `ContainerEngine-<provider ID>-<short ID>@<selector>`.
   *
   * The name does not depend on the OS of the IDE host. [descriptorOfInternalName] reverses it.
   */
  internal fun internalName(descriptor: ContainerEelDescriptor): String = INTERNAL_NAME_PREFIX + identity(descriptor)

  /** Returns the descriptor of [internalName], or null when the function [internalName] cannot give [internalName]. */
  internal fun descriptorOfInternalName(internalName: String): ContainerEelDescriptor? {
    if (!internalName.startsWith(INTERNAL_NAME_PREFIX)) return null
    val identity = internalName.substring(INTERNAL_NAME_PREFIX.length)
    val providerId = identity.substringBefore('-', missingDelimiterValue = "")
    val prefix = when (providerId) {
      DOCKER_PROVIDER_ID.value -> DockerEelPathFormat.Standard().pathPrefix
      PODMAN_PROVIDER_ID.value -> PodmanEelPathFormat().pathPrefix
      else -> return null
    }
    val root = prefix + identity.substring(providerId.length + 1)
    return descriptorOfPath(root)?.takeIf { it.rootPathString == root }
  }

  /**
   * The URI of the IJent file system of [descriptor]: `ijent://container-engine/<provider ID>-<short ID>@<selector>`.
   *
   * The authority differs from the one of the Docker plugin, `ijent://docker/<short ID>`, so the two never share a file system.
   */
  internal fun nioFsUri(descriptor: ContainerEelDescriptor): URI = URI("ijent", NIO_FS_AUTHORITY, "/" + identity(descriptor), null, null)

  /** `<provider ID>-<short ID>@<selector>`. The selector of a root has no `/`, so the last segment of the root is the rest. */
  private fun identity(descriptor: ContainerEelDescriptor): String =
    descriptor.providerId.value + "-" + descriptor.rootPathString.substringAfterLast('/')

  private const val INTERNAL_NAME_PREFIX = "ContainerEngine-"
  private const val NIO_FS_AUTHORITY = "container-engine"

  // The same values as `ContainerEelPathSyntax.pathPrefix` gives. The literals load no class in `MultiRoutingFileSystemBackend.compute`.
  private const val DOCKER_UNIX_PREFIX = "/\$docker.ij/"
  private const val DOCKER_WINDOWS_PREFIX = "//docker.ij/"
  private const val PODMAN_UNIX_PREFIX = "/\$podman.ij/"
  private const val PODMAN_WINDOWS_PREFIX = "//podman.ij/"
}
