// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import com.intellij.openapi.util.SystemInfo
import com.sun.security.auth.module.UnixSystem
import org.jetbrains.annotations.ApiStatus

/**
 * The default Docker endpoint of each OS.
 *
 * The Docker plugin and the Docker path format of Eel read the same value from here.
 */
@ApiStatus.Internal
object DockerDefaultEndpoint {
  /** The default Docker socket on Linux and the fallback on macOS. */
  const val UNIX_SOCKET: String = "unix:///var/run/docker.sock"

  /** The default named pipe of Docker on Windows. */
  const val WINDOWS_PIPE: String = "npipe:////./pipe/docker_engine"

  /**
   * The default Docker socket path for macOS.
   *
   * Modern Docker Desktop for Mac (version 4.13+) uses a user-specific socket path
   * `~/.docker/run/docker.sock` instead of the traditional Unix socket path `/var/run/docker.sock`.
   *
   * This property attempts to determine the current user's home directory to construct the correct path.
   * If the user name cannot be determined (e.g., due to security restrictions or missing native libraries),
   * it falls back to [UNIX_SOCKET].
   *
   * The value is either `unix:///Users/<username>/.docker/run/docker.sock` or [UNIX_SOCKET] as a fallback.
   */
  val macSocket: String by lazy {
    runCatching {
      val username = UnixSystem().username
      "unix:///Users/$username/.docker/run/docker.sock"
    }.getOrNull() ?: UNIX_SOCKET
  }

  /** The default endpoint of the current OS. */
  val current: String by lazy {
    when {
      SystemInfo.isMac -> macSocket
      SystemInfo.isWindows -> WINDOWS_PIPE
      else -> UNIX_SOCKET
    }
  }
}
