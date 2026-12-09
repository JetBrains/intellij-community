// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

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
val DOCKER_PROVIDER_ID: EngineProviderId = EngineProviderId("docker")

/** One row of `docker context ls --format json`. The fields follow `DockerCli.Context` of the Docker plugin. */
@ApiStatus.Internal
@Serializable
data class DockerContext(
  @SerialName("Name") val name: String,
  @SerialName("Current") val current: Boolean = false,
  @SerialName("Description") val description: String = "",
  @SerialName("DockerEndpoint") val dockerEndpoint: String = "",
)

/** One line of `docker ps --format json`. */
@Serializable
private data class DockerPsRow(
  @SerialName("ID") val id: String,
  @SerialName("Names") val names: String = "",
  @SerialName("State") val state: String = "",
  @SerialName("Image") val image: String? = null,
)

/** One element of the array of `docker container inspect`. */
@Serializable
private data class DockerInspectRow(
  @SerialName("Id") val id: String,
  @SerialName("Name") val name: String = "",
  @SerialName("State") val state: State? = null,
  @SerialName("Config") val config: Config? = null,
) {
  @Serializable
  data class State(@SerialName("Status") val status: String = "")

  @Serializable
  data class Config(@SerialName("Image") val image: String? = null)
}

/** Builds the global arguments of the `docker` CLI and parses its output into the engine types. The functions do no I/O. */
@ApiStatus.Internal
object DockerCli : EngineCliDialect {
  const val DEFAULT_EXECUTABLE: String = "docker"

  private val json = Json { ignoreUnknownKeys = true }

  /** Docker 29 prints this text when it cannot reach the socket of the engine. See the fixture `context-colima-ps`. */
  private const val ENGINE_NOT_RUNNING_TEXT = "Cannot connect to the Docker daemon"

  /** Docker 29 prints this text when a start or a stop names an absent container. See the fixtures `start-missing` and `stop-missing`. */
  private const val NO_SUCH_CONTAINER_TEXT = "No such container"

  /** Docker 29 prints this text for a context that does not exist. See the fixture `context-missing-ps`. */
  private val CONTEXT_NOT_FOUND_REGEX = Regex("""context "([^"]*)": context not found""")

  override val providerId: EngineProviderId
    get() = DOCKER_PROVIDER_ID

  fun contextListArguments(): List<String> = listOf("context", "ls", "--format", "json")

  fun globalArguments(parameters: DockerConnectionParameters): List<String> =
    parameters.context?.let { listOf("--context", it) }.orEmpty()

  /** An engine that does not run and an unknown context give [EngineResult.MissingPrerequisite]. */
  override fun missingPrerequisite(stderr: String): EngineResult.MissingPrerequisite? {
    if (stderr.contains(ENGINE_NOT_RUNNING_TEXT)) {
      return EngineResult.MissingPrerequisite(
        ContainerEngineDockerBundle.message("docker.engine.not.running"),
        summary = ContainerEngineDockerBundle.message("docker.engine.not.running.summary"),
      )
    }
    val context = CONTEXT_NOT_FOUND_REGEX.find(stderr) ?: return null
    return EngineResult.MissingPrerequisite(
      ContainerEngineDockerBundle.message("docker.context.not.found", context.groupValues[1]),
      summary = ContainerEngineDockerBundle.message("docker.context.not.found.summary"),
    )
  }

  override fun isMissingContainer(stderr: String): Boolean = stderr.contains(NO_SUCH_CONTAINER_TEXT)

  override fun parseList(output: EngineCliOutput): EngineResult<List<ContainerSnapshot>> = parseOutput(output) { stdout ->
    val snapshots = stdout.lineSequence().filter { it.isNotBlank() }.map { line ->
      val row = json.decodeFromString(DockerPsRow.serializer(), line)
      ContainerSnapshot(
        ref = ContainerRef(DOCKER_PROVIDER_ID, row.id),
        name = row.names.substringBefore(','),
        state = cliContainerState(row.state),
        image = row.image,
      )
    }.toList()
    EngineResult.Success(snapshots)
  }

  override fun parseInspect(output: EngineCliOutput): EngineResult<ContainerSnapshot> =
    parseOutput(output, inspect = true) { stdout ->
      val row = json.decodeFromString(ListSerializer(DockerInspectRow.serializer()), stdout).singleOrNull()
      if (row == null) {
        EngineResult.MissingContainer
      }
      else {
        EngineResult.Success(ContainerSnapshot(
          ref = ContainerRef(DOCKER_PROVIDER_ID, row.id),
          name = row.name.removePrefix("/"),
          state = cliContainerState(row.state?.status.orEmpty()),
          image = row.config?.image,
        ))
      }
    }

  fun parseContexts(output: EngineCliOutput): EngineResult<List<DockerContext>> = parseOutput(output) { stdout ->
    EngineResult.Success(stdout.lineSequence().filter { it.isNotBlank() }.map { json.decodeFromString(DockerContext.serializer(), it) }.toList())
  }
}
