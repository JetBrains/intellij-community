// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("IO_FILE_USAGE")

package com.intellij.platform.containerEngine.eel

import org.jetbrains.annotations.ApiStatus
import java.io.File

/**
 * The parts of a container root path that each engine path format shares.
 *
 * A root path has the form `<prefix><container ID>@<selector>/<inner path>`.
 * The engine path format owns the prefix and the selector kinds.
 * This object owns the container ID rules, the split of the root, and the escape character.
 */
@ApiStatus.Internal
object ContainerEelPathSyntax {
  /**
   * The length of the container ID in a root path.
   *
   * The value comes from the short container ID of Docker, which has 12 characters.
   * Podman uses the same length for its short container ID.
   */
  const val CONTAINER_ID_LENGTH: Int = 12

  /** The escape character of a selector. */
  const val ESCAPE_CHAR: Char = '~'

  /** The escaped form of [ESCAPE_CHAR] itself. */
  const val ESCAPED_ESCAPE_CHAR: String = "~~"

  /** The character between the container ID and the selector. */
  const val SELECTOR_SEPARATOR: Char = '@'

  /** True when the IDE runs on Windows. Then a root path has the UNC form. */
  val IS_WINDOWS: Boolean = File.separatorChar == '\\'

  /**
   * Returns the prefix of a root path for [hostName], for example `docker.ij`.
   *
   * - Unix: `/$<hostName>/`. The `$` keeps the path apart from a usual local directory.
   * - Windows: `//<hostName>/`, a UNC path. It has no `$`, because `$` has a special meaning in a Windows share name.
   */
  fun pathPrefix(hostName: String, isWindows: Boolean): String = if (isWindows) "//$hostName/" else "/\$$hostName/"

  /**
   * Makes sure that [value] is a valid container ID.
   *
   * A valid container ID has [CONTAINER_ID_LENGTH] ASCII letters or digits.
   *
   * @param type the kind of the ID in the error message, for example `Container ID`.
   * @throws IllegalArgumentException when [value] is not valid.
   */
  fun requireValidContainerId(value: String, type: String) {
    require(value.isNotEmpty()) { "$type cannot be empty" }
    require(value.length == CONTAINER_ID_LENGTH) { "$type must be $CONTAINER_ID_LENGTH characters: $value" }
    require(value.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }) {
      "$type must contain only ASCII alphanumeric characters: $value"
    }
  }

  /**
   * Splits the part of a path after its prefix into the container ID, the selector, and the inner path.
   *
   * The form is `<container ID>@<selector>/<inner path>`. The split does not validate the container ID or the selector.
   *
   * @param afterPrefix the path without the prefix of the format. It uses forward slashes.
   * @return null when the separator `@` is absent or the container ID is empty.
   */
  fun splitRoot(afterPrefix: String): ContainerRootParts? {
    val separatorIndex = afterPrefix.indexOf(SELECTOR_SEPARATOR)
    if (separatorIndex == -1) return null

    val containerId = afterPrefix.substring(0, separatorIndex)
    if (containerId.isEmpty()) return null

    val remainder = afterPrefix.substring(separatorIndex + 1)
    val slashIndex = remainder.indexOf('/')

    val selector = if (slashIndex == -1) remainder else remainder.substring(0, slashIndex)
    val innerPath = if (slashIndex == -1) null else remainder.substring(slashIndex)

    return ContainerRootParts(containerId, selector, innerPath)
  }
}

/**
 * The parts of a container root path, see [ContainerEelPathSyntax.splitRoot].
 *
 * @property containerId the text before `@`. It is not validated.
 * @property selector the encoded selector between `@` and the first `/`. It can be empty.
 * @property innerPath the path inside the container, from the first `/`. It is null when the path is only the root.
 */
@ApiStatus.Internal
data class ContainerRootParts(val containerId: String, val selector: String, val innerPath: String?)
