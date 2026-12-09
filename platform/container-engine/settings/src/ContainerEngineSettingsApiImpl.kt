// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.platform.containerEngine.EngineCliPaths
import com.intellij.platform.containerEngine.EngineContext
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.inDisplayOrder
import com.intellij.platform.containerEngine.localEngineConnection
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.containerEngine.settings.shared.EngineContextDto
import com.intellij.platform.containerEngine.settings.shared.EngineInspectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.platform.containerEngine.settings.shared.normalizeCliPath
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.where

private val LOG = fileLogger()

/**
 * Serves [ContainerEngineSettingsApi] from [EngineCliPathStore], the engine providers, and the CLI of each engine.
 *
 * The class keeps no state. A light session gets this application service as the local implementation. The backend
 * module serves the same service after the upgrade.
 *
 * An inspection covers the local environment only.
 */
internal class ContainerEngineSettingsApiImpl internal constructor(
  private val store: () -> EngineCliPathStore,
  private val providers: () -> List<EngineProvider>,
) : ContainerEngineSettingsApi {
  constructor() : this(
    store = { EngineCliPaths.getInstanceOrNull() as EngineCliPathStore },
    providers = { EngineProvider.EP_NAME.extensionList },
  )

  override suspend fun engines(): List<EngineSettingsDto> {
    val customExecutables = store().customExecutables.value
    return providers().inDisplayOrder().mapNotNull { provider ->
      val toolName = provider.toolName ?: return@mapNotNull null
      EngineSettingsDto(provider.id.value, provider.displayName, toolName, customExecutables[provider.id])
    }
  }

  override suspend fun inspect(providerId: String, customExecutable: String?): EngineInspectionDto {
    val provider = providers().firstOrNull { it.id.value == providerId }
    val toolName = provider?.toolName ?: return EngineInspectionDto(null, emptyList(), EngineStatusDto.CliNotFound)
    val detected = findExecutable(toolName)
    return try {
      inspectEngine(provider, customExecutable?.let(::normalizeCliPath)?.takeIf { it.isNotEmpty() }, detected)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("The inspection of ${provider.id} failed", e)
      EngineInspectionDto(detected, emptyList(), EngineStatusDto.CannotConnect(cannotCheck(e.message ?: e.javaClass.name)))
    }
  }

  override suspend fun saveCustomExecutables(customExecutables: Map<String, String>) {
    val listed = engines().mapTo(HashSet()) { EngineProviderId(it.providerId) }
    store().replaceCustomExecutables(listed, customExecutables.mapKeys { EngineProviderId(it.key) })
  }
}

/**
 * Runs the steps of an inspection of [provider] in the local environment.
 *
 * 1. List the contexts with [customExecutable].
 * 2. Take the context that the tool uses for a command without a context from that list.
 * 3. List the containers of that context.
 *
 * A result that is not a success ends the inspection. An absent executable gives [EngineStatusDto.CliNotFound].
 * Each other result gives [EngineStatusDto.CannotConnect]. The contexts of step 1 stay in the answer when a later step fails.
 */
private suspend fun inspectEngine(provider: EngineProvider, customExecutable: String?, detected: String?): EngineInspectionDto {
  val parameters = provider.connectionParameters(null, customExecutable)
  val listed = provider.listContexts(LocalEelDescriptor, parameters)
  val listedContexts = listed.valueOrNull()
  val contexts = listedContexts.orEmpty().map { it.toDto() }
  fun inspection(status: EngineStatusDto) = EngineInspectionDto(detected, contexts, status)
  fun failed(result: EngineResult<*>) =
    inspection(if (isExecutableAbsent(result)) EngineStatusDto.CliNotFound else cannotConnect(result, provider.displayName))

  if (listedContexts == null) return failed(listed)
  val defaultContext = provider.toolDefaultOf(listedContexts)
  val connection = when (defaultContext) {
    is EngineResult.Success -> localEngineConnection(provider, defaultContext.value, customExecutable)
    EngineResult.Unsupported, is EngineResult.MissingPrerequisite, EngineResult.MissingContainer, is EngineResult.Failure ->
      return failed(defaultContext)
  }
  val operations = provider.operations(connection)
  val containers = operations.valueOrNull()?.list() ?: return failed(operations)
  val count = containers.valueOrNull()?.size ?: return failed(containers)
  return inspection(EngineStatusDto.Connected(count))
}

/** Returns the value of a [EngineResult.Success], or null for each other result. */
private fun <T> EngineResult<T>.valueOrNull(): T? =
  when (this) {
    is EngineResult.Success -> value
    EngineResult.Unsupported, is EngineResult.MissingPrerequisite, EngineResult.MissingContainer, is EngineResult.Failure -> null
  }

private fun isExecutableAbsent(result: EngineResult<*>): Boolean = result is EngineResult.MissingPrerequisite && result.isExecutableAbsent

private fun cannotConnect(result: EngineResult<*>, engineName: String): EngineStatusDto =
  EngineStatusDto.CannotConnect(engineProblemOf(result, engineName) ?: cannotCheck(null))

private fun EngineContext.toDto(): EngineContextDto = EngineContextDto(name, endpoint, isCurrent)

/** Returns the path of [toolName] in the `PATH` of the local environment, or null when the environment does not find it. */
private suspend fun findExecutable(toolName: String): String? =
  try {
    LocalEelDescriptor.toEelApi().exec.where(toolName)?.toString()
  }
  catch (_: EelUnavailableException) {
    null
  }

/** Returns the problem of an inspection that gave no cause. [line] is the message of the exception, or null when there is none. */
private fun cannotCheck(line: String?): EngineProblemDto =
  EngineProblemDto.Reason(ContainerEngineSettingsBackendBundle.message("problem.cannot.check"), outputLines = listOfNotNull(line))
