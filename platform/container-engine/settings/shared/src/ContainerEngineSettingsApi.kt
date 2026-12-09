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
 * The Container Engines settings page reads and changes the engine state through this API.
 * The state has one entry for each engine with a CLI, the custom path of that CLI, and the inspection of the engine.
 *
 * The backend owns the store of the custom CLI paths and runs each process. The paths are paths of the backend host.
 * The inspection covers the local environment only.
 */
@ApiStatus.Internal
@Rpc
interface ContainerEngineSettingsApi : RemoteApi<Unit> {
  /** The engines with a CLI, in the order of the engine providers. The call starts no process. */
  suspend fun engines(): List<EngineSettingsDto>

  /**
   * Inspects the engine of the provider [providerId] with the CLI [customExecutable], or with the default CLI when it is null.
   *
   * The call finds the CLI in the `PATH`, lists the contexts, and counts the containers of the current context.
   * It starts processes. A provider that the backend does not know, or that has no CLI, gives [EngineStatusDto.CliNotFound].
   */
  suspend fun inspect(providerId: @NonNls String, customExecutable: @NlsSafe String?): EngineInspectionDto

  /**
   * Saves [customExecutables] in one edit of the store. The key is the ID of a provider.
   *
   * The map replaces the saved paths of the providers that [engines] returns.
   * A listed provider without an entry has no custom path, and a blank path is the same as no entry.
   * The saved paths of the other providers stay, and an entry for another provider is ignored.
   */
  suspend fun saveCustomExecutables(customExecutables: Map<@NonNls String, @NlsSafe String>)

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
 * An engine with a CLI.
 *
 * @property toolName the name of the command line tool of the engine, for example `docker`.
 * @property customExecutable the path of the CLI that the user set, or null when the user set none.
 */
@ApiStatus.Internal
@Serializable
data class EngineSettingsDto(
  val providerId: @NonNls String,
  val displayName: @Nls String,
  val toolName: @NlsSafe String,
  val customExecutable: @NlsSafe String?,
)

/**
 * The result of [ContainerEngineSettingsApi.inspect].
 *
 * @property detectedExecutable the path of the CLI in the `PATH`, or null when the `PATH` has none.
 * @property contexts the contexts that the CLI lists. The list is empty when the CLI gave no answer.
 */
@ApiStatus.Internal
@Serializable
data class EngineInspectionDto(
  val detectedExecutable: @NlsSafe String?,
  val contexts: List<EngineContextDto>,
  val status: EngineStatusDto,
)

/**
 * A context of an engine: a Docker context or a Podman system connection.
 *
 * @property endpoint the endpoint of the context, or an empty text when the CLI gives none.
 * @property isCurrent true when the CLI uses the context for a command without a context.
 */
@ApiStatus.Internal
@Serializable
data class EngineContextDto(val name: @NlsSafe String, val endpoint: @NlsSafe String, val isCurrent: Boolean)

/** The state of an engine after an inspection. */
@ApiStatus.Internal
@Serializable
sealed interface EngineStatusDto {
  /** The backend found no CLI, neither the custom one nor one in the `PATH`. */
  @Serializable
  data object CliNotFound : EngineStatusDto

  /** The engine listed its containers. [containerCount] counts the running and the stopped containers. */
  @Serializable
  data class Connected(val containerCount: Int) : EngineStatusDto

  /** The CLI exists, and the engine did not answer. [problem] tells why. */
  @Serializable
  data class CannotConnect(val problem: EngineProblemDto) : EngineStatusDto
}

/** Why the engine did not answer. The settings page shows the cause sentence and the details. */
@ApiStatus.Internal
@Serializable
sealed interface EngineProblemDto {
  /**
   * A localized cause sentence with the details of the failed call.
   *
   * @property text the cause sentence, for example "The Podman engine does not run or does not answer."
   * @property call the CLI call that gave the failure, or null when no call gave it.
   * @property outputLines the lines of the output of the CLI, or an empty list when it gave no output.
   * The backend limits the number and the length of the lines.
   */
  @Serializable
  data class Reason(
    val text: @Nls String,
    val call: EngineCallDto? = null,
    val outputLines: List<@NlsSafe String> = emptyList(),
  ) : EngineProblemDto
}

/**
 * A call of an engine CLI without its output.
 *
 * @property commandLine the command line of the call, or an empty text when the backend has none.
 * @property exitCode the exit code of the process, or null when the process gave none.
 * @property noExitCode why the process gave no exit code. The value has no meaning when [exitCode] is not null.
 */
@ApiStatus.Internal
@Serializable
data class EngineCallDto(
  val commandLine: @NlsSafe String,
  val exitCode: Int?,
  val noExitCode: NoExitCode = NoExitCode.UNKNOWN,
) {
  /** Why a process has no exit code. */
  enum class NoExitCode {
    /** The OS or the launcher did not start the process. */
    NOT_STARTED,

    /** The process did not end in the time limit. */
    TIMED_OUT,

    /** The process started and gave no exit code. */
    UNKNOWN,
  }
}
