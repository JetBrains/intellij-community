// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.KeyContext
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration

private val LOG = logger<ContainerDeployEnvironment>()

/**
 * An engine connection of a listing.
 *
 * @property connection the connection. The ID of a saved connection is the ID of its saved record.
 * The ID of another connection has the value of [key].
 * @property key the key of the engine. See [EngineConnectionKeys].
 * @property failure the failure of the tool default of a connection without a context, or null.
 * The IDE does not list the containers of such a connection.
 * @property hasContext false for a saved connection without a context.
 */
internal class EffectiveConnection(
  val connection: EngineConnection,
  val key: EngineConnectionKey,
  val failure: ContainerFailure? = null,
  val hasContext: Boolean = true,
) {
  val providerAndKey: Pair<EngineProviderId, EngineConnectionKey> get() = connection.providerId to key
}

/**
 * The effective connections of one listing, each with the result of the listing function.
 *
 * @property isDetectionFailed true when the tool of a provider exists in the local environment and gave no tool default.
 */
internal class EffectiveListing<R>(val entries: List<Pair<EffectiveConnection, R>>, val isDetectionFailed: Boolean)

/** Returns the connection that the tool default [context] of [provider] gives in the local environment. */
internal fun detectedConnection(provider: EngineProvider, context: String?): EffectiveConnection {
  val key = checkNotNull(EngineConnectionKeys.of(LocalEelDescriptor, context))
  val name = provider.displayNameOfContext(context)
  val parameters = provider.parametersOfContext(context)
  return EffectiveConnection(EngineConnection(EngineConnectionId(key.value), name, provider.id, LocalEelDescriptor, parameters), key)
}

/**
 * Returns the saved [connection] with its key.
 *
 * A connection with a context gets the key of that context. A connection without a context uses [toolDefault].
 * [ToolDefault.Known] gives the context to the key and to the parameters.
 * [ToolDefault.Unknown] gives the key without a context and the failure of the tool default.
 * A connection of an unknown [provider] gets the key without a context.
 *
 * @param environmentKey the key of the environment of [connection].
 */
internal fun keyedSavedConnection(
  connection: EngineConnection,
  provider: EngineProvider?,
  toolDefault: ToolDefault?,
  environmentKey: EngineConnectionKey,
): EffectiveConnection {
  val explicit = provider?.contextOf(connection.parameters)
  if (provider == null || explicit != null) {
    val key = checkNotNull(EngineConnectionKeys.of(connection.accessEnvironment, explicit))
    return EffectiveConnection(connection, key, hasContext = explicit != null)
  }
  return when (toolDefault) {
    is ToolDefault.Known -> {
      val key = checkNotNull(EngineConnectionKeys.of(connection.accessEnvironment, toolDefault.context))
      val parameters = connection.parameters + provider.parametersOfContext(toolDefault.context)
      EffectiveConnection(connection.copy(parameters = parameters), key, hasContext = false)
    }
    is ToolDefault.Unknown -> EffectiveConnection(connection, environmentKey, toolDefault.failure, hasContext = false)
    null -> EffectiveConnection(connection, environmentKey, hasContext = false)
  }
}

/**
 * Returns the connections of a listing, without duplicates by the provider and the key.
 *
 * The order is the order of [detected], then the order in which [saved] gives a new key.
 * For one key, the first saved connection with a context wins. Without one, the first saved connection without a failure wins.
 * Without one, the first saved connection wins.
 * The saved connection takes the position of the detected connection with the same key.
 * A saved connection with a failure never replaces a detected connection without a failure. The listing drops it.
 */
internal fun mergeEffectiveConnections(detected: List<EffectiveConnection>, saved: List<EffectiveConnection>): List<EffectiveConnection> {
  fun rank(connection: EffectiveConnection): Int = (if (connection.hasContext) 0 else 2) + (if (connection.failure == null) 0 else 1)

  val bestSaved = LinkedHashMap<Pair<EngineProviderId, EngineConnectionKey>, EffectiveConnection>()
  for (connection in saved) {
    val current = bestSaved[connection.providerAndKey]
    if (current == null || rank(connection) < rank(current)) bestSaved[connection.providerAndKey] = connection
  }
  val merged = LinkedHashMap<Pair<EngineProviderId, EngineConnectionKey>, EffectiveConnection>()
  for (connection in detected) merged.putIfAbsent(connection.providerAndKey, connection)
  for ((key, connection) in bestSaved) {
    val replaced = merged[key]
    if (connection.failure != null && replaced != null && replaced.failure == null) {
      LOG.debug { "The connection ${connection.connection.name} has no tool default, and the detected connection has the same key $key" }
      continue
    }
    merged[key] = connection
  }
  return merged.values.toList()
}

/**
 * Returns the connection for [key] of a container root path of [provider], or null when no connection has the key. No step does I/O.
 *
 * The steps:
 * 1. A saved connection with a context, and the key of that context is [key].
 * 2. A saved connection without a context, whose environment key is a prefix of [key]. The key gives the context.
 *    [lookup] gives the cached tool default of the connection.
 *    The step rejects a connection whose tool default gives another key, or whose tool default is unavailable.
 *    It accepts a connection with a tool default that gives [key], and a connection with no cached tool default.
 *    The first connection with a tool default that gives [key] wins. Then the first connection with no cached tool default wins.
 * 3. A new connection, when [key] is a key of the local environment. The key gives the context.
 *
 * @param lookup returns the cached tool default of a saved connection without a context, or null when the cache has none.
 * The second argument is the key of the environment of the connection.
 */
internal fun resolveConnectionByKey(
  provider: EngineProvider,
  key: EngineConnectionKey,
  saved: List<EngineConnection>,
  lookup: (EngineConnection, EngineConnectionKey) -> CachedToolDefault?,
): EngineConnection? {
  val ofProvider = saved.filter { it.providerId == provider.id }.mapNotNull { connection ->
    EngineConnectionKeys.environmentKey(connection.accessEnvironment)?.let { connection to it }
  }
  for ((connection, _) in ofProvider) {
    val context = provider.contextOf(connection.parameters) ?: continue
    if (EngineConnectionKeys.of(connection.accessEnvironment, context) == key) return connection
  }
  var best: EngineConnection? = null
  var bestContext: KeyContext? = null
  var bestRank = Int.MAX_VALUE
  for ((connection, environmentKey) in ofProvider) {
    if (provider.contextOf(connection.parameters) != null) continue
    val keyContext = EngineConnectionKeys.contextOfKey(key, environmentKey) ?: continue
    val rank = when (val cached = lookup(connection, environmentKey)) {
      is CachedToolDefault.Known -> if (EngineConnectionKeys.of(connection.accessEnvironment, cached.context) == key) 0 else continue
      CachedToolDefault.Unavailable -> continue
      null -> 1
    }
    if (rank < bestRank) {
      best = connection
      bestContext = keyContext
      bestRank = rank
    }
  }
  if (best != null && bestContext != null) {
    return best.copy(parameters = best.parameters + provider.parametersOfContext(bestContext.context))
  }
  val localKey = checkNotNull(EngineConnectionKeys.environmentKey(LocalEelDescriptor))
  val context = (EngineConnectionKeys.contextOfKey(key, localKey) ?: return null).context
  val name = provider.displayNameOfContext(context)
  return EngineConnection(EngineConnectionId(key.value), name, provider.id, LocalEelDescriptor, provider.parametersOfContext(context))
}

/**
 * The [ContainerDeployEnvironment] that finds the engines with the tool defaults of the providers.
 * [PlatformContainerDeployEnvironment] gives it the application services.
 *
 * The tool defaults come from [toolDefaults], which keeps the last answer of each tool, see [ToolDefaultCache].
 *
 * @param providers the providers, in the order of their registration.
 * @param savedConnections the saved connections at the moment of the call.
 * @param toolDefaults the cache of the tool defaults.
 */
internal open class DiscoveringContainerDeployEnvironment(
  private val providers: () -> List<EngineProvider>,
  private val savedConnections: () -> List<EngineConnection>,
  private val toolDefaults: () -> ToolDefaultCache,
) : ContainerDeployEnvironment {
  private class SavedEntry(val index: Int, val connection: EngineConnection, val environmentKey: EngineConnectionKey)

  private class Group(val provider: EngineProvider?, val environment: EelDescriptor, val environmentKey: EngineConnectionKey) {
    val saved = mutableListOf<SavedEntry>()
  }

  private class GroupOutcome<R>(
    val detected: List<EffectiveConnection>,
    val saved: List<Pair<Int, EffectiveConnection>>,
    val results: Map<Pair<EngineProviderId, EngineConnectionKey>, R>,
    val isDetectionFailed: Boolean,
  )

  override fun findProvider(id: EngineProviderId): EngineProvider? = providers().firstOrNull { it.id == id }

  override suspend fun resolveConnection(providerId: EngineProviderId, key: EngineConnectionKey): EngineConnection? {
    val provider = findProvider(providerId) ?: return null
    val cache = toolDefaults()
    return resolveConnectionByKey(provider, key, savedConnections()) { connection, environmentKey ->
      cache.lookup(ToolDefaultKey(provider.id, environmentKey, connection.parameters))
    }
  }

  /**
   * Gets the tool default of each provider in the local environment, and of each provider and environment of a saved connection
   * without a context. The calls run at the same time, each with the limit [discoveryTimeout].
   * The listing of an engine starts when its own tool defaults are known.
   */
  override suspend fun <R> listEffective(discoveryTimeout: Duration, listing: suspend (EffectiveConnection) -> R): EffectiveListing<R> =
    coroutineScope {
      val providersById = LinkedHashMap<EngineProviderId, EngineProvider>()
      for (provider in providers()) providersById.putIfAbsent(provider.id, provider)
      val localKey = checkNotNull(EngineConnectionKeys.environmentKey(LocalEelDescriptor))
      val groups = LinkedHashMap<Pair<EngineProviderId, EngineConnectionKey>, Group>()
      for (provider in providersById.values) groups[provider.id to localKey] = Group(provider, LocalEelDescriptor, localKey)
      savedConnections().forEachIndexed { index, connection ->
        val environmentKey = EngineConnectionKeys.environmentKey(connection.accessEnvironment)
        if (environmentKey == null) {
          LOG.debug { "The connection ${connection.name} has the environment ${connection.accessEnvironment}, which has no key" }
          return@forEachIndexed
        }
        val group = groups.getOrPut(connection.providerId to environmentKey) {
          Group(providersById[connection.providerId], connection.accessEnvironment, environmentKey)
        }
        group.saved += SavedEntry(index, connection, environmentKey)
      }
      val cache = toolDefaults()
      val outcomes = groups.values.map { group -> async { resolveGroup(group, localKey, cache, discoveryTimeout, listing) } }.awaitAll()
      val ordered = mergeEffectiveConnections(
        detected = outcomes.flatMap { it.detected },
        saved = outcomes.flatMap { it.saved }.sortedBy { it.first }.map { it.second },
      )
      val results = HashMap<Pair<EngineProviderId, EngineConnectionKey>, R>()
      for (outcome in outcomes) results.putAll(outcome.results)
      @Suppress("UNCHECKED_CAST")
      EffectiveListing(ordered.map { it to results[it.providerAndKey] as R }, outcomes.any { it.isDetectionFailed })
    }

  private suspend fun <R> resolveGroup(
    group: Group,
    localKey: EngineConnectionKey,
    cache: ToolDefaultCache,
    discoveryTimeout: Duration,
    listing: suspend (EffectiveConnection) -> R,
  ): GroupOutcome<R> = coroutineScope {
    val provider = group.provider
    val isLocal = group.environmentKey == localKey
    val needed = LinkedHashMap<Map<String, String>, String>()
    if (provider != null) {
      if (isLocal) needed[emptyMap()] = provider.displayName
      for (entry in group.saved) {
        if (provider.contextOf(entry.connection.parameters) == null) needed.putIfAbsent(entry.connection.parameters, entry.connection.name)
      }
    }
    val defaults = needed.mapValues { (parameters, name) ->
      val key = ToolDefaultKey(checkNotNull(provider).id, group.environmentKey, parameters)
      async { cache.get(provider, group.environment, key, name, discoveryTimeout) }
    }.mapValues { it.value.await() }
    var isDetectionFailed = false
    val detected = mutableListOf<EffectiveConnection>()
    if (provider != null && isLocal) {
      when (val own = defaults.getValue(emptyMap())) {
        is ToolDefault.Known -> detected += detectedConnection(provider, own.context)
        is ToolDefault.Unknown -> if (!own.isExecutableAbsent) isDetectionFailed = true
      }
    }
    val saved = group.saved.map { entry ->
      entry.index to keyedSavedConnection(entry.connection, provider, defaults[entry.connection.parameters], entry.environmentKey)
    }
    val winners = mergeEffectiveConnections(detected, saved.map { it.second })
    val listed = winners.map { winner -> async { winner.providerAndKey to listing(winner) } }.awaitAll()
    GroupOutcome(detected, saved, listed.toMap(), isDetectionFailed)
  }
}

/** Reads the service [EngineConnectionList], the extension point of [EngineProvider], and the service [ContainerToolDefaults]. */
internal object PlatformContainerDeployEnvironment : DiscoveringContainerDeployEnvironment(
  providers = { EngineProvider.EP_NAME.extensionList },
  savedConnections = { EngineConnectionList.getInstanceOrNull()?.connections?.value.orEmpty() },
  toolDefaults = { ContainerToolDefaults.cache() },
)
