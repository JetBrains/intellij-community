// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * The application store of the saved engine connections. It is the [EngineConnectionList] of the IDE.
 *
 * The file `containerEngines.xml` holds configuration only, and the IDE does not roam it.
 * [connections] holds each saved entry that this IDE can restore, in the saved order.
 * An entry that this IDE cannot restore stays in the saved state without a change, and is absent from [connections].
 * See [toConnectionOrNull].
 *
 * An edit can come from any thread. [connections] holds the result of an edit when the edit returns.
 */
@State(
  name = "ContainerEngineConnections",
  category = SettingsCategory.TOOLS,
  storages = [Storage(value = "containerEngines.xml", roamingType = RoamingType.DISABLED)],
)
internal class EngineConnectionStore
  : SerializablePersistentStateComponent<EngineConnectionStoreState>(EngineConnectionStoreState()), MutableEngineConnectionList {

  private val lock = Any()

  private val mutableConnections = MutableStateFlow<List<EngineConnection>>(emptyList())

  override val connections: StateFlow<List<EngineConnection>> = mutableConnections.asStateFlow()

  override fun loadState(state: EngineConnectionStoreState) {
    synchronized(lock) {
      super.loadState(state)
      publish()
    }
  }

  /**
   * Saves a new connection with a random UUID as its ID, and returns it.
   *
   * @throws IllegalArgumentException when the store cannot save [accessEnvironment]. See [toSaved].
   */
  override fun add(name: @NlsSafe String, providerId: EngineProviderId, accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineConnection {
    val connection = EngineConnection(EngineConnectionId(UUID.randomUUID().toString()), name, providerId, accessEnvironment, parameters)
    val saved = connection.toSaved()
    edit { it + saved }
    return connection
  }

  /**
   * Replaces the saved entry with the ID of [connection]. The entry keeps its place in the list.
   *
   * @return false when no saved entry has this ID. The state does not change then.
   * @throws IllegalArgumentException when the store cannot save the access environment. See [toSaved].
   */
  override fun replace(connection: EngineConnection): Boolean {
    val saved = connection.toSaved()
    return edit { entries ->
      val index = entries.indexOfFirst { it.id == saved.id }
      if (index < 0) null else entries.toMutableList().also { it[index] = saved }
    }
  }

  /**
   * Removes the saved entry with [id].
   *
   * @return false when no saved entry has this ID.
   */
  override fun remove(id: EngineConnectionId): Boolean = edit { entries ->
    val remaining = entries.filter { it.id != id.value }
    if (remaining.size == entries.size) null else remaining
  }

  /** Applies [change] to the saved entries. A null result of [change] keeps the state, and the function returns false. */
  private inline fun edit(change: (List<SavedEngineConnection>) -> List<SavedEngineConnection>?): Boolean {
    synchronized(lock) {
      val next = change(state.connections) ?: return false
      updateState { it.copy(connections = next) }
      publish()
      return true
    }
  }

  private fun publish() {
    mutableConnections.value = state.connections.mapNotNull { it.toConnectionOrNull() }
  }
}
