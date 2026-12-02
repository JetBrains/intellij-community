// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
   * Saves [connection] as a new entry at the end of the list.
   *
   * @return false when a saved entry has the ID of [connection]. The state does not change then.
   * @throws IllegalArgumentException when the store cannot save the access environment. See [toSaved].
   */
  override fun add(connection: EngineConnection): Boolean {
    val saved = connection.toSaved()
    return edit { entries -> if (entries.any { it.id == saved.id }) null else entries + saved }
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

  /**
   * See [MutableEngineConnectionList.save].
   *
   * @throws IllegalArgumentException when the store cannot save the access environment of a connection. The state does not change then.
   */
  override fun save(removed: List<EngineConnectionId>, replaced: List<EngineConnection>, added: List<EngineConnection>): EngineConnectionSave {
    val replacedEntries = replaced.map { it to it.toSaved() }
    val addedEntries = added.map { it to it.toSaved() }
    val removedIds = removed.mapTo(HashSet()) { it.value }
    var result: EngineConnectionSave = EngineConnectionSave.Saved
    edit { entries ->
      val next = entries.filterTo(ArrayList()) { it.id !in removedIds }
      for ((connection, entry) in replacedEntries) {
        val index = next.indexOfFirst { it.id == entry.id }
        if (index < 0) {
          result = EngineConnectionSave.Missing(connection)
          return@edit null
        }
        next[index] = entry
      }
      for ((connection, entry) in addedEntries) {
        if (next.any { it.id == entry.id }) {
          result = EngineConnectionSave.DuplicateId(connection)
          return@edit null
        }
        next += entry
      }
      next
    }
    return result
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
