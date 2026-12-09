// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.util.xmlb.annotations.XCollection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * The saved state of [ContainerEngineViewState].
 *
 * The field is `var`, because the deserializer sets it. Code changes the state only with `copy`.
 *
 * @property hiddenEngines the IDs of the providers of the hidden engines.
 */
@ApiStatus.Internal
data class ContainerEngineViewStateData(
  @XCollection(propertyElementName = "hiddenEngines", elementName = "engine", valueAttributeName = "provider")
  @JvmField var hiddenEngines: List<String> = emptyList(),
)

/**
 * The application-wide view state of the container engines.
 * It holds the engines that the user hid in the lists of containers.
 *
 * "Connect to Remote" and "File | Open" share this state.
 * A hidden engine gets no container listing, but the lists still ask its tool for the tool default.
 * The state is not configuration, so the IDE does not roam it.
 *
 * An edit can come from any thread. [hiddenEngines] holds the result of an edit when [setHidden] returns.
 */
@ApiStatus.Internal
@Service(Service.Level.APP)
@State(
  name = "ContainerEngineViewState",
  category = SettingsCategory.TOOLS,
  storages = [Storage(StoragePathMacros.NON_ROAMABLE_FILE)],
)
class ContainerEngineViewState
  : SerializablePersistentStateComponent<ContainerEngineViewStateData>(ContainerEngineViewStateData()) {

  private val lock = Any()

  private val mutableHiddenEngines = MutableStateFlow<Set<EngineProviderId>>(emptySet())

  /** The IDs of the providers of the hidden engines. */
  val hiddenEngines: StateFlow<Set<EngineProviderId>> = mutableHiddenEngines.asStateFlow()

  /** A reload without the component, for example after the user deleted the file, gives an empty set. */
  override fun noStateLoaded() {
    loadState(ContainerEngineViewStateData())
  }

  override fun loadState(state: ContainerEngineViewStateData) {
    synchronized(lock) {
      super.loadState(state)
      publish()
    }
  }

  /** Hides the engine of [providerId] when [hidden] is true, and shows it otherwise. */
  fun setHidden(providerId: EngineProviderId, hidden: Boolean) {
    synchronized(lock) {
      val current = mutableHiddenEngines.value
      if ((providerId in current) == hidden) return
      val updated = if (hidden) current + providerId else current - providerId
      updateState { it.copy(hiddenEngines = updated.map { id -> id.value }.sorted()) }
      publish()
    }
  }

  private fun publish() {
    mutableHiddenEngines.value = state.hiddenEngines.filter { it.isNotEmpty() }.mapTo(LinkedHashSet()) { EngineProviderId(it) }
  }

  companion object {
    fun getInstance(): ContainerEngineViewState = service()
  }
}
