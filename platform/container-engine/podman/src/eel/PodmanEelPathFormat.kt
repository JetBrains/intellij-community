// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax
import com.intellij.platform.containerEngine.eel.EngineConnectionSelector
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

/**
 * The root path format of a Podman container.
 *
 * **Format:**
 * - Unix: `/$podman.ij/<container ID>@c~<connection ID>/<inner path>`
 * - Windows: `//podman.ij/<container ID>@c~<connection ID>/<inner path>`
 *
 * The selector holds the key of an engine connection, see [EngineConnectionSelector]. Podman has no other selector kind.
 * All paths use forward slashes, as in the Docker path format.
 */
@ApiStatus.Internal
class PodmanEelPathFormat @VisibleForTesting constructor(private val isWindows: Boolean) {
  constructor() : this(ContainerEelPathSyntax.IS_WINDOWS)

  val pathPrefix: String get() = if (isWindows) WINDOWS_PREFIX else UNIX_PREFIX

  /** Returns true when [path] starts with [pathPrefix]. The rest of [path] can still be invalid. */
  fun matches(path: String): Boolean = path.startsWith(pathPrefix)

  /**
   * Returns the root path of the container [containerId] of the connection [connectionKey].
   *
   * @throws IllegalArgumentException when [containerId] is not a valid container ID or [connectionKey] is empty.
   */
  fun buildRootPath(containerId: String, connectionKey: EngineConnectionKey): PodmanEelPath =
    PodmanEelPath(pathPrefix, containerId, connectionKey, "")

  /**
   * Parses [path] into its parts.
   *
   * @param path a path with forward slashes as separators.
   * @return null when [path] has another prefix, an invalid container ID, or a selector that names no engine connection.
   */
  fun parse(path: String): PodmanEelPath? {
    if (!matches(path)) return null
    val parts = ContainerEelPathSyntax.splitRoot(path.substring(pathPrefix.length)) ?: return null
    val connectionKey = EngineConnectionSelector.decode(parts.selector) ?: return null
    return try {
      PodmanEelPath(pathPrefix, parts.containerId, connectionKey, parts.innerPath ?: "")
    }
    catch (_: IllegalArgumentException) {
      null
    }
  }

  private companion object {
    private val UNIX_PREFIX: String = ContainerEelPathSyntax.pathPrefix("podman.ij", isWindows = false)
    private val WINDOWS_PREFIX: String = ContainerEelPathSyntax.pathPrefix("podman.ij", isWindows = true)
  }
}

/**
 * A path in the [PodmanEelPathFormat].
 *
 * @property prefix the prefix of the format, for example `/$podman.ij/`.
 * @property containerId the short container ID.
 * @property connectionKey the key of the engine connection of the container.
 * @property innerPath the path inside the container. It is empty for the root.
 * @throws IllegalArgumentException when [containerId] is not a valid container ID or [connectionKey] is empty.
 */
@ApiStatus.Internal
data class PodmanEelPath(
  val prefix: String,
  val containerId: String,
  val connectionKey: EngineConnectionKey,
  val innerPath: String,
) {
  init {
    ContainerEelPathSyntax.requireValidContainerId(containerId, "Container ID")
    require(connectionKey.value.isNotEmpty()) { "Engine connection key cannot be empty" }
  }

  /** The root path without [innerPath]. */
  val rootPathString: String
    get() = "$prefix$containerId${ContainerEelPathSyntax.SELECTOR_SEPARATOR}${EngineConnectionSelector.encode(connectionKey)}"

  /** Returns a path with [string] added to [innerPath]. */
  operator fun plus(string: String): PodmanEelPath = copy(innerPath = innerPath + string)

  override fun toString(): String = rootPathString + innerPath
}
