// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.platform.containerEngine.EngineCliPaths
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.settings.shared.normalizeCliPath
import com.intellij.util.xmlb.annotations.XMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The saved state of [EngineCliPathStore].
 *
 * The field is `var`, because the deserializer sets it. Code changes the state only with `copy`.
 *
 * @property executables the custom CLI path for the ID of each provider.
 */
internal data class EngineCliPathState(
  @XMap(propertyElementName = "executables", entryTagName = "executable", keyAttributeName = "provider", valueAttributeName = "path")
  @JvmField var executables: Map<String, String> = emptyMap(),
)

/**
 * The application store of the custom CLI paths. It is the [EngineCliPaths] of the IDE.
 *
 * The file `containerEngines.xml` holds configuration only, and the IDE does not roam it.
 * The store does not read the component `ContainerEngineConnections` of earlier builds. The component stays in the file.
 * Each path is normalized with [normalizeCliPath], and an entry without a provider or a path is dropped.
 *
 * An edit can come from any thread. [customExecutables] holds the result of an edit when the edit returns.
 */
@State(
  name = "ContainerEngineCliPaths",
  category = SettingsCategory.TOOLS,
  storages = [Storage(value = "containerEngines.xml", roamingType = RoamingType.DISABLED)],
)
internal class EngineCliPathStore
  : SerializablePersistentStateComponent<EngineCliPathState>(EngineCliPathState()), EngineCliPaths {

  private val lock = Any()

  private val mutableExecutables = MutableStateFlow<Map<EngineProviderId, String>>(emptyMap())

  override val customExecutables: StateFlow<Map<EngineProviderId, String>> = mutableExecutables.asStateFlow()

  override fun loadState(state: EngineCliPathState) {
    synchronized(lock) {
      super.loadState(EngineCliPathState(normalized(state.executables)))
      publish()
    }
  }

  /** A reload of the file without the component gives an empty map. */
  override fun noStateLoaded() {
    loadState(EngineCliPathState())
  }

  /**
   * Replaces the saved paths of [providers] with [executables] in one edit. The saved paths of the other providers stay.
   * An entry of [executables] for a provider that is not in [providers] is ignored.
   */
  fun replaceCustomExecutables(providers: Set<EngineProviderId>, executables: Map<EngineProviderId, String>) {
    val ids = providers.mapTo(HashSet()) { it.value }
    val replaced = normalized(executables.mapKeys { it.key.value }.filterKeys { it in ids })
    synchronized(lock) {
      updateState { state -> state.copy(executables = state.executables.filterKeys { it !in ids } + replaced) }
      publish()
    }
  }

  private fun normalized(executables: Map<String, String>): Map<String, String> =
    executables.entries
      .map { it.key to normalizeCliPath(it.value) }
      .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
      .toMap()

  private fun publish() {
    mutableExecutables.value = state.executables.entries.associate { EngineProviderId(it.key) to it.value }
  }
}
