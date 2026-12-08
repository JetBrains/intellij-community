// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.docker.DockerDefaultEndpoint
import com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormat.PathRepresentation
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointEncoder.decodeSelector
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointEncoder.encodeOrAlias
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointEncoder.encodeSelector
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax.ESCAPED_ESCAPE_CHAR
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax.ESCAPE_CHAR
import com.intellij.platform.containerEngine.eel.EngineConnectionSelector
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

@ApiStatus.Internal
operator fun PathRepresentation.plus(string: String): PathRepresentation = this.copy(innerPath = this.innerPath + string)

@ApiStatus.Internal
fun PathRepresentation.toEelDescriptor(): DockerEelDescriptor = when (containerIdentifier) {
  is DockerEelPathFormat.ContainerIdentifier.Id -> DockerContainerEelDescriptor(this)
  is DockerEelPathFormat.ContainerIdentifier.DevcontainerId -> DockerDevcontainerEelDescriptor(this)
}

/**
 * Represents different path formats for Docker containers in EEL.
 * Each format defines how to construct root paths and extract container identifiers.
 *
 * **Path Requirements**: All paths MUST be sanitized using forward slash (`/`) as the separator,
 * regardless of platform. Use [com.intellij.util.io.systemIndependentPath] to convert platform-specific
 * paths before passing to these methods. Platform-specific conversion happens via `Path.of()` when
 * constructing actual file paths.
 *
 * **Platform differences**:
 * - Unix: `/$docker.ij/...` (single `/`, with `$` prefix)
 * - Windows: `//docker.ij/...` (UNC path `//`, without `$` as it has special meaning in Windows shares)
 */
@ApiStatus.Experimental
sealed interface DockerEelPathFormat {
  /**
   * Standard Docker container path format with endpoint information.
   *
   * This format includes the Docker endpoint information encoded in the path,
   * allowing unambiguous identification of which Docker server hosts the container.
   *
   * **Endpoint Encoding:**
   * - Empty string after `@` represents the default endpoint for the current OS
   * - Non-empty values use [DockerEndpointEncoder] encoding
   *
   * **Format:**
   * - Unix: `/$docker.ij/<container_id>@<encoded_endpoint>/<inner_path>`
   * - Windows: `//docker.ij/<container_id>@<encoded_endpoint>/<inner_path>`
   *
   * **Examples:**
   * - `/$docker.ij/abc123def456@/home/user` (Unix, empty = default endpoint)
   * - `/$docker.ij/abc123def456@u~var~run~docker.sock/home/user` (Unix, custom endpoint)
   * - `//docker.ij/abc123def456@np~.~pipe~docker_engine/home/user` (Windows, custom endpoint)
   * - `/$docker.ij/abc123def456@c~<connection key>/home/user` (Unix, engine connection)
   */
  class Standard @ApiStatus.Internal @VisibleForTesting constructor(private val isWindows: Boolean) : DockerEelPathFormat {
    constructor() : this(IS_WINDOWS)

    override val pathPrefix: String get() = if (isWindows) "//docker.ij/" else $$"/$docker.ij/"

    override fun matches(path: String): Boolean = path.startsWith(pathPrefix)

    override fun buildRootPath(containerIdentifier: ContainerIdentifier, endpoint: String): PathRepresentation {
      val encodedEndpoint = encodeOrAlias(endpoint)
      return PathRepresentation(pathPrefix, containerIdentifier, encodedEndpoint, "")
    }

    override fun parse(path: String): PathRepresentation? {
      if (!matches(path)) return null
      return parseWithEndpoint(path, pathPrefix, ContainerIdentifier::Id)
    }
  }

  /**
   * DevContainer path format with endpoint information.
   *
   * This format is used for Development Containers and includes the Docker endpoint
   * information encoded in the path.
   *
   * **Endpoint Encoding:**
   * - Empty string after `@` represents the default endpoint for the current OS
   * - Non-empty values use [DockerEndpointEncoder] encoding
   *
   * **Format:**
   * - Unix: `/$devcontainer.ij/<devcontainer_id>@<encoded_endpoint>/<inner_path>`
   * - Windows: `//devcontainer.ij/<devcontainer_id>@<encoded_endpoint>/<inner_path>`
   *
   * **Examples:**
   * - `/$devcontainer.ij/abc123def456@/workspace/src` (Unix, empty = default endpoint)
   * - `//devcontainer.ij/abc123def456@np~.~pipe~docker_engine/workspace` (Windows, custom endpoint)
   */
  class Devcontainer @ApiStatus.Internal @VisibleForTesting constructor(private val isWindows: Boolean) : DockerEelPathFormat {
    constructor() : this(IS_WINDOWS)

    override val pathPrefix: String get() = if (isWindows) "//devcontainer.ij/" else $$"/$devcontainer.ij/"

    override fun matches(path: String): Boolean = path.startsWith(pathPrefix)

    override fun buildRootPath(containerIdentifier: ContainerIdentifier, endpoint: String): PathRepresentation {
      val encodedEndpoint = encodeOrAlias(endpoint)
      return PathRepresentation(pathPrefix, containerIdentifier, encodedEndpoint, "")
    }

    override fun parse(path: String): PathRepresentation? {
      if (!matches(path)) return null
      return parseWithEndpoint(path, pathPrefix, ContainerIdentifier::DevcontainerId)
    }
  }

  val pathPrefix: String

  /**
   * Constructs a root path for the container with the given identifier and endpoint.
   *
   * @param containerIdentifier The container or devcontainer identifier.
   * @param endpoint The Docker endpoint URL.
   * @return The constructed root path (without inner path).
   */
  fun buildRootPath(containerIdentifier: ContainerIdentifier, endpoint: String): PathRepresentation

  /**
   * Constructs a root path for the container with the given identifier and selector.
   *
   * The default endpoint gets the empty selector also when [selector] names it as [DockerEndpointSelector.Endpoint].
   * So one container has one root path.
   *
   * @return The constructed root path (without inner path).
   */
  @ApiStatus.Internal
  fun buildRootPath(containerIdentifier: ContainerIdentifier, selector: DockerEndpointSelector): PathRepresentation =
    PathRepresentation(pathPrefix, containerIdentifier, encodeSelector(selector), "")

  /**
   * Parses the path into its components: container identifier, endpoint, and inner path.
   *
   * @param path A sanitized path with forward slashes as separators.
   *             Use [com.intellij.util.io.systemIndependentPath] for conversion.
   * @return The parsed path representation, or null if the path doesn't match this format.
   *         The result is also null when the container identifier or the selector is not valid.
   * @see com.intellij.util.io.systemIndependentPath
   */
  fun parse(path: String): PathRepresentation?

  /**
   * Checks if the given path matches this format's prefix pattern.
   *
   * Note: This only checks the prefix. Use [parse] for full validation including container identifier format.
   *
   * @param path A sanitized path with forward slashes as separators.
   * @return true if the path starts with this format's prefix, false otherwise.
   */
  fun matches(path: String): Boolean

  /**
   * Common base class for all container identifiers.
   */
  sealed interface ContainerIdentifier {
    val value: String

    /**
     * Represents a Docker container short ID.
     * Example: "abc123def456"
     */
    @JvmInline
    value class Id(override val value: String) : ContainerIdentifier {
      init {
        ContainerEelPathSyntax.requireValidContainerId(value, "Container ID")
      }

      override fun toString(): String = value
    }

    /**
     * Represents a DevContainer short ID.
     * DevContainer IDs follow a specific format used by the DevContainers specification.
     */
    @JvmInline
    value class DevcontainerId(override val value: String) : ContainerIdentifier {
      init {
        ContainerEelPathSyntax.requireValidContainerId(value, "DevContainer ID")
      }

      override fun toString(): String = value
    }
  }

  /**
   * Represents a Docker or DevContainer path with its components.
   *
   * @property prefix The format-specific prefix (e.g., "/$docker.ij/", "//docker.ij/")
   * @property containerIdentifier The container ID or devcontainer ID
   * @property encodedEndpoint The encoded selector (e.g., "u~var~run~docker.sock", "" for default)
   * @property innerPath The path inside the container (e.g., "/home/user/file.txt")
   * @throws IllegalArgumentException when [encodedEndpoint] is not a valid selector.
   */
  class PathRepresentation @ApiStatus.Internal constructor(
    val prefix: String,
    val containerIdentifier: ContainerIdentifier,
    private val encodedEndpoint: String,
    val innerPath: String,
  ) {
    /**
     * The decoded selector of the root path.
     */
    @get:ApiStatus.Internal
    val selector: DockerEndpointSelector = decodeSelector(encodedEndpoint)

    /**
     * The decoded Docker endpoint URL (e.g., "unix:///var/run/docker.sock").
     *
     * The value is null when [selector] holds the key of an engine connection.
     */
    val endpoint: String? = selector.endpoint

    /**
     * Returns the root path (without innerPath).
     */
    val stringRoot: String = "$prefix$containerIdentifier@$encodedEndpoint"

    internal fun copy(innerPath: String = this.innerPath): PathRepresentation =
      PathRepresentation(prefix, containerIdentifier, encodedEndpoint, innerPath)

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is PathRepresentation) return false
      return prefix == other.prefix &&
             containerIdentifier == other.containerIdentifier &&
             encodedEndpoint == other.encodedEndpoint &&
             innerPath == other.innerPath
    }

    override fun hashCode(): Int {
      var result = prefix.hashCode()
      result = 31 * result + containerIdentifier.hashCode()
      result = 31 * result + encodedEndpoint.hashCode()
      result = 31 * result + innerPath.hashCode()
      return result
    }

    override fun toString(): String = stringRoot + innerPath
  }

  companion object {
    private val IS_WINDOWS: Boolean = ContainerEelPathSyntax.IS_WINDOWS

    /**
     * Detects the format of the given path.
     *
     * @param path A sanitized path with forward slashes as separators.
     *             Use [com.intellij.util.io.systemIndependentPath] for conversion.
     * @param isWindows Whether to use Windows path format (UNC paths).
     * @return The matching format, or null if no format matches.
     * @see com.intellij.util.io.systemIndependentPath
     */
    @VisibleForTesting
    fun detect(path: String, isWindows: Boolean): DockerEelPathFormat? {
      return sequenceOf(
        Standard(isWindows),
        Devcontainer(isWindows)
      ).firstOrNull { it.matches(path) }
    }

    /**
     * Detects the format of the given path using the current platform's path format.
     *
     * Priority order: [Standard], [Devcontainer].
     *
     * @param path A sanitized path with forward slashes as separators.
     *             Use [com.intellij.util.io.systemIndependentPath] for conversion.
     * @return The matching format, or null if no format matches.
     * @see com.intellij.util.io.systemIndependentPath
     */
    fun detect(path: String): DockerEelPathFormat? {
      return detect(path, IS_WINDOWS)
    }

    /**
     * Splits a path string (after prefix is removed) into its component parts.
     *
     * Format: `containerId@encodedEndpoint/innerPath` → Triple(containerId, encodedEndpoint, innerPath)
     *
     * @param afterPrefix The path string after the format prefix has been removed
     * @return Triple of (containerIdStr, encodedEndpoint, innerPath or null), or null if parsing fails
     */
    @ApiStatus.Internal
    fun parsePathSuffix(afterPrefix: String): Triple<String, String, String?>? {
      val parts = ContainerEelPathSyntax.splitRoot(afterPrefix) ?: return null
      return Triple(parts.containerId, parts.selector, parts.innerPath)
    }

    /**
     * Common parsing logic for path formats with endpoint information ([Standard] and [Devcontainer]).
     */
    private fun parseWithEndpoint(
      path: String,
      pathPrefix: String,
      createIdentifier: (String) -> ContainerIdentifier,
    ): PathRepresentation? {
      if (!path.startsWith(pathPrefix)) return null
      val afterPrefix = path.substring(pathPrefix.length)
      val parts = ContainerEelPathSyntax.splitRoot(afterPrefix) ?: return null
      return try {
        PathRepresentation(pathPrefix, createIdentifier(parts.containerId), parts.selector, parts.innerPath ?: "")
      }
      catch (_: IllegalArgumentException) {
        null
      }
    }
  }
}

/**
 * The decoded selector of a Docker root path: the part between `@` and the inner path.
 *
 * Read it with an exhaustive `when`. Code that needs a Docker endpoint must handle [Connection] explicitly.
 */
@ApiStatus.Internal
sealed interface DockerEndpointSelector {
  /**
   * The Docker endpoint URL, or null for [Connection].
   */
  val endpoint: String?
    get() = when (this) {
      Default -> DockerEndpointEncoder.getDefaultEndpoint()
      is Endpoint -> url
      is Connection -> null
    }

  /** The empty selector. It names the default endpoint of the current OS, see [DockerDefaultEndpoint.current]. */
  data object Default : DockerEndpointSelector

  /**
   * A Docker endpoint URL in the form of [DockerEndpointEncoder], for example `unix:///var/run/docker.sock`.
   */
  data class Endpoint(val url: String) : DockerEndpointSelector

  /** The key of an engine connection in the form of [EngineConnectionSelector]. The selector names no Docker endpoint. */
  data class Connection(val key: EngineConnectionKey) : DockerEndpointSelector
}

/**
 * Encodes and decodes Docker endpoint URLs for use in path formats.
 *
 * **Default Endpoint Alias:**
 * - Empty string (`""`) represents the default endpoint for the current OS
 * - Use [encodeOrAlias] to encode or return empty string for default endpoint
 * - Use [decodeOrDefault] to decode or return default endpoint for empty string
 *
 * **Encoding Rules:**
 * - Schema prefixes: unix:// → u~, npipe:// → np~, tcp:// → tcp~, ssh:// → ssh~
 * - Path separators (/) → ~
 * - Colons (:) → ~
 * - Tilde (~) → ~~
 *
 * **Decoding** (context-dependent):
 * - TCP: first ~ → : (port), rest → /
 * - SSH: first ~ before @ → : (password), first ~ after @ → : (port), rest → /
 * - Unix/npipe: all ~ → /
 *
 * **Examples:**
 * - unix:///var/run/docker.sock → u~var~run~docker.sock
 * - npipe:////./pipe/docker_engine → np~.~pipe~docker_engine
 * - tcp://192.168.1.10:2375 → tcp~192.168.1.10~2375
 * - ssh://user@host:22/var/run/docker.sock → ssh~user@host~22~var~run~docker.sock
 * - ssh://user:pass@host:22/path → ssh~user~pass@host~22~path
 * - Default endpoint → "" (empty string)
 *
 * The selector `c~<connection key>` of [EngineConnectionSelector] names no endpoint. [decode] rejects it.
 * Use [decodeSelector] to read each selector kind.
 */
@ApiStatus.Internal
object DockerEndpointEncoder {
  private const val UNIX_PREFIX = "unix://"
  private const val NPIPE_PREFIX = "npipe://"
  private const val TCP_PREFIX = "tcp://"
  private const val SSH_PREFIX = "ssh://"
  private const val WSL_PREFIX = "wsl://"
  private const val SSHCFG_PREFIX = "sshcfg://"

  private const val UNIX_ENCODED = "u~"
  private const val NPIPE_ENCODED = "np~"
  private const val TCP_ENCODED = "tcp~"
  private const val SSH_ENCODED = "ssh~"
  private const val WSL_ENCODED = "wsl~"
  private const val SSHCFG_ENCODED = "sshcfg~"

  @VisibleForTesting
  fun encode(endpoint: String): String {
    require(endpoint.isNotEmpty()) { "Endpoint cannot be empty" }
    val (schemaPrefix, remainder) = when {
      endpoint.startsWith(UNIX_PREFIX) -> UNIX_ENCODED to endpoint.removePrefix(UNIX_PREFIX).removePrefix("/")
      endpoint.startsWith(NPIPE_PREFIX) -> NPIPE_ENCODED to endpoint.removePrefix(NPIPE_PREFIX).removePrefix("//")
      endpoint.startsWith(TCP_PREFIX) -> TCP_ENCODED to endpoint.removePrefix(TCP_PREFIX)
      endpoint.startsWith(SSH_PREFIX) -> SSH_ENCODED to endpoint.removePrefix(SSH_PREFIX)
      endpoint.startsWith(WSL_PREFIX) -> WSL_ENCODED to endpoint.removePrefix(WSL_PREFIX)
      endpoint.startsWith(SSHCFG_PREFIX) -> SSHCFG_ENCODED to endpoint.removePrefix(SSHCFG_PREFIX)
      else -> throw IllegalArgumentException("Unknown Docker endpoint schema: $endpoint. Supported schemas: unix://, npipe://, tcp://, ssh://, wsl://, sshcfg://")
    }
    return schemaPrefix + escapePath(remainder)
  }

  @VisibleForTesting
  fun decode(encoded: String): String {
    require(encoded.isNotEmpty()) { "Encoded endpoint cannot be empty" }
    val (schemaPrefix, remainder, pathPrefix) = when {
      encoded.startsWith(UNIX_ENCODED) -> Triple(UNIX_PREFIX, encoded.removePrefix(UNIX_ENCODED), "/")
      encoded.startsWith(NPIPE_ENCODED) -> Triple(NPIPE_PREFIX, encoded.removePrefix(NPIPE_ENCODED), "//")
      encoded.startsWith(TCP_ENCODED) -> Triple(TCP_PREFIX, encoded.removePrefix(TCP_ENCODED), "")
      encoded.startsWith(SSH_ENCODED) -> Triple(SSH_PREFIX, encoded.removePrefix(SSH_ENCODED), "")
      encoded.startsWith(WSL_ENCODED) -> Triple(WSL_PREFIX, encoded.removePrefix(WSL_ENCODED), "")
      encoded.startsWith(SSHCFG_ENCODED) -> Triple(SSHCFG_PREFIX, encoded.removePrefix(SSHCFG_ENCODED), "")
      else -> throw IllegalArgumentException("Unknown encoded Docker endpoint: $encoded. Expected prefixes: u~, np~, tcp~, ssh~, wsl~, sshcfg~")
    }
    return schemaPrefix + pathPrefix + unescapePath(remainder, schemaPrefix)
  }

  fun getDefaultEndpoint(): String = DockerDefaultEndpoint.current

  fun getDefaultEndpointAlias(): String = ""

  fun isDefaultEndpoint(endpoint: String): Boolean = endpoint == getDefaultEndpoint()

  fun encodeOrAlias(endpoint: String): String =
    if (isDefaultEndpoint(endpoint)) getDefaultEndpointAlias() else encode(endpoint)

  fun decodeOrDefault(encoded: String): String =
    if (encoded.isEmpty()) getDefaultEndpoint() else decode(encoded)

  /**
   * Returns the encoded form of [selector]. The default endpoint gets the empty alias in each form.
   */
  fun encodeSelector(selector: DockerEndpointSelector): String = when (selector) {
    DockerEndpointSelector.Default -> getDefaultEndpointAlias()
    is DockerEndpointSelector.Endpoint -> encodeOrAlias(selector.url)
    is DockerEndpointSelector.Connection -> EngineConnectionSelector.encode(selector.key)
  }

  /**
   * Decodes each selector kind of a Docker root path.
   *
   * @throws IllegalArgumentException when [encoded] is not a valid selector.
   */
  fun decodeSelector(encoded: String): DockerEndpointSelector = when {
    encoded.isEmpty() -> DockerEndpointSelector.Default
    EngineConnectionSelector.hasPrefix(encoded) -> DockerEndpointSelector.Connection(
      EngineConnectionSelector.decode(encoded) ?: throw IllegalArgumentException("Invalid engine connection selector: $encoded")
    )
    else -> DockerEndpointSelector.Endpoint(decode(encoded))
  }

  private fun escapePath(path: String): String = buildString {
    // All schemas: escape all slashes and colons
    // SSH decoder will restore password colon using context
    for (char in path) {
      when (char) {
        '/', ':' -> append(ESCAPE_CHAR)
        ESCAPE_CHAR -> append(ESCAPED_ESCAPE_CHAR)
        else -> append(char)
      }
    }
  }

  private fun unescapePath(escaped: String, schemaPrefix: String): String = buildString {
    var firstColonRestored = false
    var secondColonRestored = false
    val atIndex = if (schemaPrefix == SSH_PREFIX) escaped.indexOf('@') else -1

    var i = 0
    while (i < escaped.length) {
      when {
        // ~~ → ~
        escaped[i] == ESCAPE_CHAR && i + 1 < escaped.length && escaped[i + 1] == ESCAPE_CHAR -> {
          append(ESCAPE_CHAR)
          i += 2
        }
        // Single ~ → context-dependent
        escaped[i] == ESCAPE_CHAR -> {
          append(
            when (schemaPrefix) {
              SSH_PREFIX -> when {
                atIndex >= 0 && i < atIndex && !firstColonRestored -> {
                  firstColonRestored = true; ':'
                }
                atIndex in 0..i && !secondColonRestored -> {
                  secondColonRestored = true; ':'
                }
                atIndex < 0 && !firstColonRestored -> {
                  firstColonRestored = true; ':'
                }  // No @, treat as TCP
                else -> '/'
              }
              TCP_PREFIX -> if (!firstColonRestored) {
                firstColonRestored = true; ':'
              }
              else '/'
              else -> '/'  // Unix/npipe
            }
          )
          i++
        }
        else -> {
          append(escaped[i])
          i++
        }
      }
    }
  }
}
