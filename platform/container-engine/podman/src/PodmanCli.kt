// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.EngineCliDialect
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.cliContainerState
import com.intellij.platform.containerEngine.parseOutput
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
val PODMAN_PROVIDER_ID: EngineProviderId = EngineProviderId("podman")

/** One element of `podman system connection list --format json`. The fields follow `PodmanSystemConnection` of the Docker plugin. */
@ApiStatus.Internal
@Serializable
data class PodmanSystemConnection(
  @SerialName("Name") val name: String,
  @SerialName("URI") val uri: String = "",
  @SerialName("Default") val default: Boolean = false,
  @SerialName("IsMachine") val isMachine: Boolean = false,
)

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
@ApiStatus.Internal
object PodmanCli : EngineCliDialect {
  const val DEFAULT_EXECUTABLE: String = "podman"

  private val json = Json { ignoreUnknownKeys = true }

  /** Podman 6 prints this text when it cannot reach the socket of the engine. See the fixture `url-down-ps`. */
  private const val ENGINE_NOT_RUNNING_TEXT = "Cannot connect to Podman"

  /** Podman 6 prints this text when a start or a stop names an absent container. See the fixtures `start-missing` and `stop-missing`. */
  private const val NO_SUCH_CONTAINER_TEXT = "no such container"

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
      return EngineResult.MissingPrerequisite(
        ContainerEnginePodmanBundle.message("podman.engine.not.running"),
        summary = ContainerEnginePodmanBundle.message("podman.engine.not.running.summary"),
      )
    }
    val connection = CONNECTION_NOT_FOUND_REGEX.find(stderr) ?: return null
    return EngineResult.MissingPrerequisite(
      ContainerEnginePodmanBundle.message("podman.connection.not.found", connection.groupValues[1]),
      summary = ContainerEnginePodmanBundle.message("podman.connection.not.found.summary"),
    )
  }

  override fun isMissingContainer(stderr: String): Boolean = stderr.contains(NO_SUCH_CONTAINER_TEXT)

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
