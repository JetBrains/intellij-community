// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.DockerCli
import com.intellij.platform.containerEngine.mapSuccess
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.PodmanCli
import com.intellij.platform.containerEngine.runAndParse
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.containerEngine.settings.shared.EngineCandidateDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionChangesDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineDiscoveryDto
import com.intellij.platform.containerEngine.settings.shared.EngineProviderDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveResultDto
import com.intellij.platform.containerEngine.settings.shared.EngineSelectorsDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsStateDto
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.where

/**
 * Serves [ContainerEngineSettingsApi] from [EngineConnectionStore], the engine providers, and the CLI of each engine.
 *
 * The class keeps no state. A light session gets this application service as the local implementation. The backend
 * module serves the same service after the upgrade.
 *
 * An [AccessEnvironmentDto] that does not resolve gives the answer of a call that changed nothing.
 * For [save], that answer is [EngineSaveProblemDto.EnvironmentUnavailable].
 */
internal class ContainerEngineSettingsApiImpl internal constructor(
  private val store: () -> MutableEngineConnectionList,
  private val providers: () -> List<EngineProvider>,
  private val projectEnvironments: () -> List<EelDescriptor>,
) : ContainerEngineSettingsApi {
  constructor() : this(
    store = { EngineConnectionList.getInstanceOrNull() as MutableEngineConnectionList },
    providers = { EngineProvider.EP_NAME.extensionList },
    projectEnvironments = { ProjectManager.getInstance().openProjects.map { it.getEelDescriptor() } },
  )

  override suspend fun state(): EngineSettingsStateDto = EngineSettingsStateDto(
    providers = providers().map { EngineProviderDto(it.id.value, it.displayName, it.toolName) },
    accessEnvironments = (listOf(LocalEelDescriptor) + projectEnvironments()).distinct().mapNotNull { it.toDtoOrNull() },
    connections = store().connections.value.mapNotNull { it.toDtoOrNull() },
  )

  override suspend fun discover(accessEnvironment: AccessEnvironmentDto, providerId: String): EngineDiscoveryDto {
    val environment = accessEnvironment.toDescriptorOrNull()
    val provider = providers().firstOrNull { it.id.value == providerId }
    if (environment == null || provider == null) return EngineDiscoveryDto(emptyList(), null)
    val result = discoverCandidates(provider, environment)
    val candidates = when (result) {
      is EngineResult.Success -> result.value.mapNotNull { it.toDtoOrNull() }
      is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer,
      is EngineResult.Failure,
      -> emptyList()
    }
    return EngineDiscoveryDto(candidates, engineProblemOf(result))
  }

  override suspend fun save(changes: EngineConnectionChangesDto): EngineSaveResultDto {
    val updated = changes.updated.map { it.toSavableConnectionOrNull() ?: return environmentUnavailable(it) }
    val added = changes.added.map { it.toSavableConnectionOrNull() ?: return environmentUnavailable(it) }
    val store = store()
    val problem = when (val result = store.save(changes.removed.map(::EngineConnectionId), updated, added)) {
      is EngineConnectionSave.Saved -> null
      is EngineConnectionSave.Missing -> EngineSaveProblemDto.ConnectionMissing(result.connection.name)
      is EngineConnectionSave.DuplicateId -> EngineSaveProblemDto.DuplicateId(result.connection.name)
    }
    return if (problem == null) EngineSaveResultDto.Saved(store.connections.value.mapNotNull { it.toDtoOrNull() })
    else EngineSaveResultDto.Failed(problem)
  }

  override suspend fun listSelectors(accessEnvironment: AccessEnvironmentDto, providerId: String, executable: String): EngineSelectorsDto {
    val environment = accessEnvironment.toDescriptorOrNull() ?: return EngineSelectorsDto(emptyList(), null)
    val listed = listSelectorNames(environment, EngineProviderId(providerId), executable)
    val names = when (listed) {
      is EngineResult.Success -> listed.value
      is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer,
      is EngineResult.Failure,
      -> emptyList()
    }
    return EngineSelectorsDto(names, engineProblemOf(listed))
  }

  override suspend fun findExecutable(accessEnvironment: AccessEnvironmentDto, executable: String): String? {
    val environment = accessEnvironment.toDescriptorOrNull() ?: return null
    return try {
      environment.toEelApi().exec.where(executable)?.toString()
    }
    catch (_: EelUnavailableException) {
      null
    }
  }
}

/**
 * Runs the CLI of [providerId] that lists the Docker contexts or the Podman system connections.
 * Another engine provider gives [EngineResult.Unsupported].
 */
private suspend fun listSelectorNames(
  accessEnvironment: EelDescriptor,
  providerId: EngineProviderId,
  executable: String,
): EngineResult<List<String>> =
  when (providerId) {
    DOCKER_PROVIDER_ID ->
      EelEngineCliLauncher.runAndParse(accessEnvironment, executable, DockerCli.contextListArguments(), DockerCli::parseContexts)
        .mapSuccess { contexts -> contexts.map { it.name } }
    PODMAN_PROVIDER_ID ->
      EelEngineCliLauncher.runAndParse(accessEnvironment, executable, PodmanCli.connectionListArguments(), PodmanCli::parseConnections)
        .mapSuccess { connections -> connections.map { it.name } }
    else -> EngineResult.Unsupported
  }

/** Returns the DTO of this access environment, or null when the store cannot save it. See [canSave]. */
internal fun EelDescriptor.toDtoOrNull(): AccessEnvironmentDto? =
  if (canSave(this)) AccessEnvironmentDto(savedRootPath(this), name) else null

/** Returns the access environment of this DTO in the way that the store restores it, or null when it does not resolve. */
internal fun AccessEnvironmentDto.toDescriptorOrNull(): EelDescriptor? = restoreAccessEnvironment(rootPath)

internal fun EngineConnection.toDtoOrNull(): EngineConnectionDto? {
  val environment = accessEnvironment.toDtoOrNull() ?: return null
  return EngineConnectionDto(id.value, name, providerId.value, environment, parameters)
}

internal fun EngineConnectionDto.toConnectionOrNull(): EngineConnection? {
  val environment = accessEnvironment.toDescriptorOrNull() ?: return null
  return EngineConnection(EngineConnectionId(id), name, EngineProviderId(providerId), environment, parameters)
}

/** Returns the connection of this DTO, or null when its access environment does not resolve or the store cannot save it. */
private fun EngineConnectionDto.toSavableConnectionOrNull(): EngineConnection? =
  toConnectionOrNull()?.takeIf { canSave(it.accessEnvironment) }

private fun environmentUnavailable(connection: EngineConnectionDto): EngineSaveResultDto =
  EngineSaveResultDto.Failed(EngineSaveProblemDto.EnvironmentUnavailable(connection.name, connection.accessEnvironment.name))

private fun EngineCandidate.toDtoOrNull(): EngineCandidateDto? {
  val environment = accessEnvironment.toDtoOrNull() ?: return null
  return EngineCandidateDto(name, providerId.value, environment, parameters, isToolDefault)
}
