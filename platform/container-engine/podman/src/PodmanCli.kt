// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.EngineCliDialect
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineInstanceId
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.cliContainerState
import com.intellij.platform.containerEngine.parseOutput
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal val PODMAN_PROVIDER_ID: EngineProviderId = EngineProviderId("podman")

/** One element of `podman system connection list --format json`. The fields follow `PodmanSystemConnection` of the Docker plugin. */
@Serializable
internal data class PodmanSystemConnection(
  @SerialName("Name") val name: String,
  @SerialName("URI") val uri: String = "",
  @SerialName("Default") val default: Boolean = false,
  @SerialName("IsMachine") val isMachine: Boolean = false,
)

/** The part of `podman info --format json` that identifies the engine instance. */
@Serializable
private data class PodmanInfo(
  @SerialName("host") val host: Host,
  @SerialName("store") val store: Store,
) {
  @Serializable
  data class Host(@SerialName("hostname") val hostname: String = "")

  @Serializable
  data class Store(@SerialName("graphRoot") val graphRoot: String = "")
}

/** One element of the array of `podman ps --format json`. */
@Serializable
private data class PodmanPsRow(
  @SerialName("Id") val id: String,
  @SerialName("Names") val names: List<String> = emptyList(),
  @SerialName("State") val state: String = "",
  @SerialName("Image") val image: String? = null,
)

/** One element of the array of `podman container inspect`. */
@Serializable
private data class PodmanInspectRow(
  @SerialName("Id") val id: String,
  @SerialName("Name") val name: String = "",
  @SerialName("State") val state: State? = null,
  @SerialName("ImageName") val imageName: String? = null,
) {
  @Serializable
  data class State(@SerialName("Status") val status: String = "")
}

/** Builds the global arguments of the `podman` CLI and parses its output into the engine types. The functions do no I/O. */
internal object PodmanCli : EngineCliDialect {
  const val DEFAULT_EXECUTABLE: String = "podman"

  private val json = Json { ignoreUnknownKeys = true }

  /** Podman 6 prints this text when it cannot reach the socket of the engine. See the fixture `url-down-ps`. */
  private const val ENGINE_NOT_RUNNING_TEXT = "Cannot connect to Podman"

  /** Podman 6 prints this text for a system connection that does not exist. See the fixture `connection-missing-ps`. */
  private val CONNECTION_NOT_FOUND_REGEX = Regex("""connection "([^"]*)" not found""")

  override val providerId: EngineProviderId
    get() = PODMAN_PROVIDER_ID

  fun connectionListArguments(): List<String> = listOf("system", "connection", "list", "--format", "json")

  fun globalArguments(parameters: PodmanConnectionParameters): List<String> =
    parameters.connection?.let { listOf("--connection", it) }.orEmpty()

  /** An engine that does not run and an unknown system connection give [EngineResult.MissingPrerequisite]. */
  override fun missingPrerequisite(stderr: String): EngineResult.MissingPrerequisite? {
    if (stderr.contains(ENGINE_NOT_RUNNING_TEXT)) {
      return EngineResult.MissingPrerequisite(ContainerEnginePodmanBundle.message("podman.engine.not.running"))
    }
    val connection = CONNECTION_NOT_FOUND_REGEX.find(stderr) ?: return null
    return EngineResult.MissingPrerequisite(ContainerEnginePodmanBundle.message("podman.connection.not.found", connection.groupValues[1]))
  }

  /**
   * Builds the identity from the host name and the storage root of `podman info`.
   *
   * Podman reports no ID of the engine. The storage root tells a root engine from a rootless engine on the same host.
   */
  override fun parseInstanceId(output: EngineCliOutput): EngineResult<EngineInstanceId> = parseOutput(output) {
    val info = json.decodeFromString(PodmanInfo.serializer(), it)
    if (info.host.hostname.isBlank() || info.store.graphRoot.isBlank()) {
      EngineResult.Failure(output.exitCode, "podman info has no host name or storage root")
    }
    else {
      EngineResult.Success(EngineInstanceId("${info.host.hostname}:${info.store.graphRoot}"))
    }
  }

  override fun parseList(output: EngineCliOutput): EngineResult<List<ContainerSnapshot>> = parseOutput(output) { stdout ->
    val snapshots = json.decodeFromString(ListSerializer(PodmanPsRow.serializer()), stdout).map { row ->
      ContainerSnapshot(
        ref = ContainerRef(PODMAN_PROVIDER_ID, row.id),
        name = row.names.firstOrNull().orEmpty(),
        state = cliContainerState(row.state),
        image = row.image,
      )
    }
    EngineResult.Success(snapshots)
  }

  override fun parseInspect(output: EngineCliOutput): EngineResult<ContainerSnapshot> =
    parseOutput(output, inspect = true) { stdout ->
      val row = json.decodeFromString(ListSerializer(PodmanInspectRow.serializer()), stdout).singleOrNull()
      if (row == null) {
        EngineResult.MissingContainer
      }
      else {
        EngineResult.Success(ContainerSnapshot(
          ref = ContainerRef(PODMAN_PROVIDER_ID, row.id),
          name = row.name,
          state = cliContainerState(row.state?.status.orEmpty()),
          image = row.imageName,
        ))
      }
    }

  fun parseConnections(output: EngineCliOutput): EngineResult<List<PodmanSystemConnection>> = parseOutput(output) { stdout ->
    EngineResult.Success(json.decodeFromString(ListSerializer(PodmanSystemConnection.serializer()), stdout))
  }
}
