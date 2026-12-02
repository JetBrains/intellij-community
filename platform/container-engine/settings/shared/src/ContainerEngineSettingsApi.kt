// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.shared

import com.intellij.ide.rpc.awaitWithLocalFallback
import com.intellij.openapi.components.service
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls

/**
 * The engine state that the Container Engines settings page reads and changes: the engine providers, the access environments,
 * the saved engine connections, the discovery, and the CLI calls of the parameter editors.
 *
 * The backend owns the store of the engine connections and runs each process. An access environment crosses as an
 * [AccessEnvironmentDto]. The backend resolves it in the form that the store saves.
 */
@ApiStatus.Internal
@Rpc
interface ContainerEngineSettingsApi : RemoteApi<Unit> {
  /** The engine providers, the access environments that a page can save, and the saved engine connections. */
  suspend fun state(): EngineSettingsStateDto

  /**
   * Runs the discovery of the engine provider [providerId] in [accessEnvironment].
   *
   * The result has no candidates and no problem when the backend does not know the engine provider or cannot resolve
   * the access environment.
   */
  suspend fun discover(accessEnvironment: AccessEnvironmentDto, providerId: @NonNls String): EngineDiscoveryDto

  /**
   * Saves [connection] as a new engine connection with the ID of [connection].
   *
   * @return false when an engine connection with this ID exists, or when the backend cannot resolve the access environment.
   */
  suspend fun add(connection: EngineConnectionDto): Boolean

  /**
   * Replaces the saved engine connection with the ID of [connection]. The engine connection keeps its place in the list.
   *
   * @return false when no saved engine connection has this ID, or when the backend cannot resolve the access environment.
   */
  suspend fun update(connection: EngineConnectionDto): Boolean

  /**
   * Removes the saved engine connection with [id].
   *
   * @return false when no saved engine connection has this ID.
   */
  suspend fun remove(id: @NonNls String): Boolean

  /**
   * Lists the choices of the selector of the engine provider [providerId] with the CLI [executable] in [accessEnvironment].
   * The selector is the Docker context or the Podman system connection.
   */
  suspend fun listSelectors(
    accessEnvironment: AccessEnvironmentDto,
    providerId: @NonNls String,
    executable: @NonNls String,
  ): EngineSelectorsDto

  /** Returns the path of [executable] in the `PATH` of [accessEnvironment], or null when the access environment does not find it. */
  suspend fun findExecutable(accessEnvironment: AccessEnvironmentDto, executable: @NonNls String): @NlsSafe String?

  companion object {
    /**
     * Resolves the API of this session. A light session has no backend to wait for, so it gets the application service
     * that the backend baseline module registers behind this interface. The backend module serves the same service
     * after the upgrade.
     */
    suspend fun getInstance(): ContainerEngineSettingsApi =
      LiteRemoteApiProviderService.awaitWithLocalFallback(remoteApiDescriptor<ContainerEngineSettingsApi>()) {
        service<ContainerEngineSettingsApi>()
      }
  }
}

/**
 * An access environment in the form that the store of the engine connections saves.
 *
 * @property rootPath the root path of an `EelPathBoundDescriptor`, or null for the local environment.
 * @property name the name of the access environment to show. The backend ignores it when it resolves the access environment.
 */
@ApiStatus.Internal
@Serializable
data class AccessEnvironmentDto(val rootPath: @NonNls String?, val name: @NlsSafe String) {
  val isLocal: Boolean get() = rootPath == null
}

/**
 * An engine provider.
 *
 * @property toolName the name of the command line tool of the engine, for example `docker`, or null when the engine has no such tool.
 */
@ApiStatus.Internal
@Serializable
data class EngineProviderDto(val id: @NonNls String, val displayName: @Nls String, val toolName: @NlsSafe String? = null)

/** A saved engine connection. [parameters] are the connection parameters. */
@ApiStatus.Internal
@Serializable
data class EngineConnectionDto(
  val id: @NonNls String,
  val name: @NlsSafe String,
  val providerId: @NonNls String,
  val accessEnvironment: AccessEnvironmentDto,
  val parameters: Map<String, String>,
)

/**
 * An engine that the discovery found. [parameters] are the connection parameters.
 *
 * @property isToolDefault true when the tool of the engine uses this engine for a command without a selector.
 * For Docker, it is the current context. For Podman, it is the default system connection.
 */
@ApiStatus.Internal
@Serializable
data class EngineCandidateDto(
  val name: @Nls String,
  val providerId: @NonNls String,
  val accessEnvironment: AccessEnvironmentDto,
  val parameters: Map<String, String>,
  val isToolDefault: Boolean = false,
)

/**
 * The input of the settings page.
 *
 * @property accessEnvironments the local environment first, then the environment of each open project.
 * The list holds only the access environments that the store can save.
 * @property connections the saved engine connections in the saved order.
 */
@ApiStatus.Internal
@Serializable
data class EngineSettingsStateDto(
  val providers: List<EngineProviderDto>,
  val accessEnvironments: List<AccessEnvironmentDto>,
  val connections: List<EngineConnectionDto>,
)

/** The result of the discovery of one engine provider. [problem] is null when the discovery is not a problem for the user. */
@ApiStatus.Internal
@Serializable
data class EngineDiscoveryDto(val candidates: List<EngineCandidateDto>, val problem: EngineProblemDto?)

/** The choices of a selector. [problem] is null when the listing is not a problem for the user. */
@ApiStatus.Internal
@Serializable
data class EngineSelectorsDto(val names: List<@NlsSafe String>, val problem: EngineProblemDto?)

/** Why the discovery or a listing of the CLI found nothing. The settings page shows it as a localized text. */
@ApiStatus.Internal
@Serializable
sealed interface EngineProblemDto {
  /** A localized reason, for example an absent executable or a tool that did not answer in time. */
  @Serializable
  data class Reason(val text: @Nls String) : EngineProblemDto

  /**
   * The CLI failed.
   *
   * @property exitCode the exit code of the CLI, or null when no CLI process ended.
   * @property errorLine the first line of the error output, or null when the error output is empty.
   */
  @Serializable
  data class CliFailed(val exitCode: Int?, val errorLine: @NlsSafe String?) : EngineProblemDto
}
