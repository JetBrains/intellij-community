// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/**
 * The typed form of the connection parameters of a Podman connection.
 *
 * @property executable the path of the `podman` executable in the access environment, or null for `podman` from the `PATH`.
 * @property connection the name of the Podman system connection, or null for the connection that the CLI selects by default.
 * Without a system connection, the CLI uses the native engine of the access environment.
 */
@ApiStatus.Internal
data class PodmanConnectionParameters(
  val executable: @NonNls String? = null,
  val connection: @NonNls String? = null,
) {
  fun toMap(): Map<String, String> = buildMap {
    executable?.let { put(EXECUTABLE_KEY, it) }
    connection?.let { put(CONNECTION_KEY, it) }
  }

  companion object {
    const val EXECUTABLE_KEY: String = "executable"
    const val CONNECTION_KEY: String = "connection"

    /** Reads the connection parameters. A blank value is the same as an absent value. */
    fun of(parameters: Map<String, String>): PodmanConnectionParameters = PodmanConnectionParameters(
      executable = parameters[EXECUTABLE_KEY]?.takeIf { it.isNotBlank() },
      connection = parameters[CONNECTION_KEY]?.takeIf { it.isNotBlank() },
    )
  }
}
