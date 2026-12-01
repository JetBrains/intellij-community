// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/**
 * The typed form of the connection parameters of a Docker connection.
 *
 * @property executable the path of the `docker` executable in the access environment, or null for `docker` from the `PATH`.
 * @property context the name of the Docker context, or null for the context that the CLI selects by default.
 */
@ApiStatus.Internal
data class DockerConnectionParameters(
  val executable: @NonNls String? = null,
  val context: @NonNls String? = null,
) {
  fun toMap(): Map<String, String> = buildMap {
    executable?.let { put(EXECUTABLE_KEY, it) }
    context?.let { put(CONTEXT_KEY, it) }
  }

  companion object {
    const val EXECUTABLE_KEY: String = "executable"
    const val CONTEXT_KEY: String = "context"

    /** Reads the connection parameters. A blank value is the same as an absent value. */
    fun of(parameters: Map<String, String>): DockerConnectionParameters = DockerConnectionParameters(
      executable = parameters[EXECUTABLE_KEY]?.takeIf { it.isNotBlank() },
      context = parameters[CONTEXT_KEY]?.takeIf { it.isNotBlank() },
    )
  }
}
