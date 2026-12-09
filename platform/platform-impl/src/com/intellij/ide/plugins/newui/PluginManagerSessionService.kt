// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PendingDynamicPluginInstall
import com.intellij.ide.plugins.PluginEnableDisableAction
import com.intellij.ide.plugins.PluginEnabledState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService.Exclusion
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.util.Pair
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A session is required to store plugin information between calls.
 * Both the client and the host should have their own session.
 * The session is created when PluginManagerConfigurable opens and ends when the user presses cancel or apply.
 */
@Service
@ApiStatus.Internal
class PluginManagerSessionService {
  private val sessions: MutableMap<UUID, PluginManagerSession> = ConcurrentHashMap()

  fun createSession(sessionId: String): PluginManagerSession {
    return sessions.computeIfAbsent(UUID.fromString(sessionId)) { PluginManagerSession(sessionId) }
  }

  fun getSession(sessionId: UUID): PluginManagerSession? {
    return sessions[sessionId]
  }

  fun getSessions(): List<PluginManagerSession> {
    return sessions.values.toList()
  }

  fun getSession(sessionId: String): PluginManagerSession? {
    return sessions[UUID.fromString(sessionId)]
  }

  fun removeSession(sessionId: String) {
    sessions.remove(UUID.fromString(sessionId))
  }

  fun removeSession(sessionId: UUID) {
    sessions.remove(sessionId)
  }

  companion object {
    @JvmStatic
    fun getInstance(): PluginManagerSessionService = service()
  }
}

@ApiStatus.Internal
class PluginManagerSession(val sessionId: String) {
  val dynamicPluginsToInstall: MutableMap<PluginId, PendingDynamicPluginInstall> = ConcurrentHashMap()
  val pluginsToRemoveOnCancel: MutableSet<IdeaPluginDescriptorImpl> = ConcurrentCollectionFactory.createConcurrentSet()
  val dynamicPluginsToUninstall: MutableSet<IdeaPluginDescriptor> = ConcurrentCollectionFactory.createConcurrentSet()
  @Volatile internal var bundleRestartStaging: MutableSet<PluginId>? = null
  val dependentToRequiredListMap: MutableMap<PluginId, MutableSet<PluginId>> = ConcurrentHashMap()
  val installsInProgress:  MutableMap<PluginId, PluginUiModel> = ConcurrentHashMap()
  val updatesInProgress:  MutableMap<PluginId, PluginUiModel> = ConcurrentHashMap()
  val pendingUpdatesToReplace: MutableSet<PluginId> = ConcurrentCollectionFactory.createConcurrentSet()
  var isUiDisposedWithApply: Boolean = false

  val errorPluginsToDisable: MutableSet<PluginId> = ConcurrentCollectionFactory.createConcurrentSet()

  /**
   * Implementation-detail plugins that the user disables directly.
   * Apply disables only these implementation-detail plugins.
   * An implementation-detail plugin that a dependency change disables stays enabled.
   */
  val implementationDetailsToDisable: MutableSet<PluginId> = ConcurrentCollectionFactory.createConcurrentSet()
  val uninstalledPlugins: MutableSet<PluginId> = ConcurrentCollectionFactory.createConcurrentSet()
  val pluginStates: MutableMap<PluginId, PluginEnabledState?> = mutableMapOf()
  val statesDiff: MutableMap<IdeaPluginDescriptor, Pair<PluginEnableDisableAction, PluginEnabledState>> = ConcurrentHashMap()
  var needRestart = false

  val pluginUpdateSourceStates: MutableMap<PluginId, PluginUpdateSourceState> = ConcurrentHashMap()
  val pluginUpdateSourceStatesDiff: MutableMap<PluginId, PluginUpdateSourceChangedState> = ConcurrentHashMap()
  val pluginUpdateExclusionStates: MutableMap<PluginId, PluginUpdateExclusionState> = ConcurrentHashMap()

  fun isPluginDisabled(pluginId: PluginId): Boolean = !isPluginEnabled(pluginId)
  
  fun isPluginEnabled(pluginId: PluginId): Boolean {
    return pluginStates[pluginId]?.isEnabled ?: true
  }
}
@Serializable
@ApiStatus.Internal
data class PluginUpdateSourceState(val value: PluginUpdateSource?)

@Serializable
@ApiStatus.Internal
class PluginUpdateSourceChangedState(val initialValue: PluginUpdateSourceState, val newValue: PluginUpdateSourceState) {
  fun isChanged(): Boolean {
    return initialValue != newValue
  }
}

@Serializable
@ApiStatus.Internal
data class PluginUpdateExclusionState(val value: Exclusion?)
