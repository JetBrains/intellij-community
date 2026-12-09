// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.EngineCliPaths
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.inDisplayOrder
import com.intellij.platform.containerEngine.localEngineConnection
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

private val LOG = logger<ContainerDeployEnvironment>()

/**
 * The engine of one provider in the local environment, for the tool default of its provider.
 *
 * @property provider the provider of the engine.
 * @property context the tool default, or null when the engine has no named context or the tool gave no answer.
 * @property connection the connection to the engine.
 * @property key the key of the engine. See [EngineConnectionKeys].
 * @property failure the failure of the call of the tool default, or null when the tool answered.
 * The IDE does not list the containers of such an engine.
 */
internal class LocalEngine(
  val provider: EngineProvider,
  val context: String?,
  val connection: EngineConnection,
  val key: EngineConnectionKey,
  val failure: ContainerFailure? = null,
)

/**
 * Returns the engine of [provider] in the local environment for [context] and the custom [executable].
 * The function does no I/O.
 */
internal fun localEngine(provider: EngineProvider, context: String?, executable: String?, failure: ContainerFailure? = null): LocalEngine {
  val key = checkNotNull(EngineConnectionKeys.of(LocalEelDescriptor, context))
  return LocalEngine(provider, context, localEngineConnection(provider, context, executable), key, failure)
}

/**
 * Returns the connection for [key] of a container root path of [provider], or null when no engine has the key. The function does no I/O.
 *
 * A key of the local environment gives the engine with the context of the key.
 * A stored path keeps its own context, also when the tool default is another context.
 * An `env-` key gives null, because the IDE has no engine in another environment.
 *
 * @param executable the custom executable of [provider], or null.
 */
internal fun resolveConnectionByKey(provider: EngineProvider, key: EngineConnectionKey, executable: String?): EngineConnection? {
  val localKey = checkNotNull(EngineConnectionKeys.environmentKey(LocalEelDescriptor))
  val context = EngineConnectionKeys.contextOfKey(key, localKey) ?: return null
  return localEngineConnection(provider, context.context, executable)
}

/**
 * The [ContainerDeployEnvironment] that finds the engines with the tool defaults of the providers.
 * [PlatformContainerDeployEnvironment] gives it the application services.
 *
 * The tool defaults come from [toolDefaults], which keeps the last answer of each tool, see [ToolDefaultCache].
 *
 * @param providers the providers. [listEngines] orders the engines with [inDisplayOrder].
 * @param customExecutables the custom CLI paths at the moment of the call.
 * @param toolDefaults the cache of the tool defaults.
 */
internal open class DiscoveringContainerDeployEnvironment(
  private val providers: () -> List<EngineProvider>,
  private val customExecutables: () -> Map<EngineProviderId, String>,
  private val toolDefaults: () -> ToolDefaultCache,
) : ContainerDeployEnvironment {
  override fun findProvider(id: EngineProviderId): EngineProvider? = providers().firstOrNull { it.id == id }

  override val toolDefaultChanges: Flow<Unit>
    get() = toolDefaults().changes

  override fun retryToolDefault(providerId: EngineProviderId) {
    toolDefaults().dropKeptFailure(providerId)
  }

  override suspend fun resolveConnection(providerId: EngineProviderId, key: EngineConnectionKey): EngineConnection? {
    val provider = findProvider(providerId) ?: return null
    return resolveConnectionByKey(provider, key, customExecutables()[providerId])
  }

  /**
   * Gets the tool default of each provider in the local environment.
   * The calls run at the same time, each with the limit [discoveryTimeout].
   * The listing of an engine starts when its own tool default is known.
   */
  override suspend fun <R> listEngines(discoveryTimeout: Duration, listing: suspend (LocalEngine) -> R): List<Pair<LocalEngine, R>> =
    coroutineScope {
      val providersById = LinkedHashMap<EngineProviderId, EngineProvider>()
      for (provider in providers().inDisplayOrder()) providersById.putIfAbsent(provider.id, provider)
      val executables = customExecutables()
      val cache = toolDefaults()
      val localKey = checkNotNull(EngineConnectionKeys.environmentKey(LocalEelDescriptor))
      providersById.values.map { provider ->
        async {
          val engine = findEngine(provider, executables[provider.id], localKey, cache, discoveryTimeout)
          engine?.let { it to listing(it) }
        }
      }.awaitAll().filterNotNull()
    }

  /** Returns the engine of [provider], a failed engine when the tool gave no answer, or null when the executable is absent. */
  private suspend fun findEngine(
    provider: EngineProvider,
    executable: String?,
    localKey: EngineConnectionKey,
    cache: ToolDefaultCache,
    discoveryTimeout: Duration,
  ): LocalEngine? {
    val key = ToolDefaultKey(provider.id, localKey, provider.connectionParameters(null, executable))
    return when (val default = cache.get(provider, LocalEelDescriptor, key, provider.displayName, discoveryTimeout)) {
      is ToolDefault.Known -> localEngine(provider, default.context, executable)
      is ToolDefault.Unknown -> {
        if (default.isExecutableAbsent) {
          LOG.debug { "The tool of ${provider.id} is absent" }
          null
        }
        else {
          localEngine(provider, null, executable, default.failure)
        }
      }
    }
  }
}

/** Reads the service [EngineCliPaths], the extension point of [EngineProvider], and the service [ContainerToolDefaults]. */
internal object PlatformContainerDeployEnvironment : DiscoveringContainerDeployEnvironment(
  providers = { EngineProvider.EP_NAME.extensionList },
  customExecutables = { EngineCliPaths.getInstanceOrNull()?.customExecutables?.value.orEmpty() },
  toolDefaults = { ContainerToolDefaults.cache() },
)
