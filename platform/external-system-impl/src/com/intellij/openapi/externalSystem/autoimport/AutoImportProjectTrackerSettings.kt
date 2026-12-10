// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.autoimport

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros.WORKSPACE_FILE
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.DefaultAutoReloadType
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.observable.properties.AtomicProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.observable.util.transform
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.project.Project
import com.intellij.util.applyIf
import org.jetbrains.annotations.ApiStatus

@State(name = "AutoImportSettings", storages = [Storage(WORKSPACE_FILE)])
class AutoImportProjectTrackerSettings : ExternalSystemProjectTrackerSettings,
                                         PersistentStateComponent<AutoImportProjectTrackerSettings.State> {

  private val storedAutoReloadTypes = AtomicProperty(StoredAutoReloadTypes())

  internal val autoReloadTypesProperty: ObservableProperty<out Map<ProjectSystemId, AutoReloadType>> =
    storedAutoReloadTypes.transform { it.values }

  internal val autoReloadTypes by autoReloadTypesProperty

  /**
   * Registers the build tool with the [systemId] until the [parentDisposable] is disposed.
   * The build tool stays registered while at least one of its registrations is alive.
   */
  internal fun registerBuildTool(systemId: ProjectSystemId, parentDisposable: Disposable) {
    storedAutoReloadTypes.updateAndGet { it.withRegistration(systemId) }
    parentDisposable.whenDisposed {
      storedAutoReloadTypes.updateAndGet { it.withoutRegistration(systemId) }
    }
  }

  internal var defaultAutoReloadType: AutoReloadType
    get() = storedAutoReloadTypes.get().default
    set(value) {
      storedAutoReloadTypes.updateAndGet { it.withDefault(value) }
    }

  override fun getAutoReloadType(systemId: ProjectSystemId): AutoReloadType {
    return storedAutoReloadTypes.get().get(systemId)
  }

  override fun setAutoReloadType(systemId: ProjectSystemId, autoReloadType: AutoReloadType) {
    storedAutoReloadTypes.updateAndGet { it.with(systemId, autoReloadType) }
  }

  @Deprecated("Use getAutoReloadType(ProjectSystemId) and setAutoReloadType(ProjectSystemId, AutoReloadType) instead")
  override var autoReloadType: AutoReloadType
    get() = storedAutoReloadTypes.get().getStrictest()
    set(value) {
      storedAutoReloadTypes.updateAndGet { it.withAll(value) }
    }

  override fun getState(): State {
    val autoReloadTypes = storedAutoReloadTypes.get()
    return State(
      defaultAutoReloadType = autoReloadTypes.default,
      buildToolAutoReloadTypes = HashMap(autoReloadTypes.buildTools)
    )
  }

  override fun loadState(state: State) {
    val legacyAutoReloadType = state.autoReloadType
    val defaultAutoReloadType = state.defaultAutoReloadType
    val buildToolAutoReloadTypes = state.buildToolAutoReloadTypes
    storedAutoReloadTypes.updateAndGet {
      it.copy(
        default = defaultAutoReloadType ?: AutoReloadType.SELECTIVE,
        buildTools = buildToolAutoReloadTypes.toMap()
      ).applyIf(legacyAutoReloadType != null) {
        withAll(legacyAutoReloadType!!)
      }
    }
  }

  data class State(
    var autoReloadType: AutoReloadType? = null,
    var defaultAutoReloadType: AutoReloadType? = null,
    var buildToolAutoReloadTypes: MutableMap<String, AutoReloadType> = HashMap(),
  )

  private data class StoredAutoReloadTypes(
    val default: AutoReloadType = AutoReloadType.SELECTIVE,
    val buildTools: Map<String, AutoReloadType> = emptyMap(),
    val registrations: Map<ProjectSystemId, Int> = emptyMap(),
  ) {

    val values: Map<ProjectSystemId, AutoReloadType>
      get() = registrations.keys.associateWith { get(it) }

    fun get(systemId: ProjectSystemId): AutoReloadType =
      buildTools[systemId.id]
      ?: DefaultAutoReloadType.EP_NAME.computeSafeIfAny { if (it.systemId == systemId) it.autoReloadType else null }
      ?: default

    fun with(systemId: ProjectSystemId, autoReloadType: AutoReloadType): StoredAutoReloadTypes =
      copy(buildTools = buildTools + (systemId.id to autoReloadType))

    fun withDefault(autoReloadType: AutoReloadType): StoredAutoReloadTypes =
      copy(default = autoReloadType)

    fun withRegistration(systemId: ProjectSystemId): StoredAutoReloadTypes =
      copy(registrations = registrations + (systemId to (registrations[systemId] ?: 0) + 1))

    fun withoutRegistration(systemId: ProjectSystemId): StoredAutoReloadTypes {
      val count = registrations[systemId]
      return when {
        count == null -> this
        count > 1 -> copy(registrations = registrations + (systemId to count - 1))
        else -> copy(registrations = registrations - systemId)
      }
    }

    fun getStrictest(): AutoReloadType =
      values.values.maxByOrNull { it.ordinal } ?: default

    fun withAll(autoReloadType: AutoReloadType): StoredAutoReloadTypes =
      copy(
        default = autoReloadType,
        buildTools = buildMap {
          for (systemId in buildTools.keys) {
            put(systemId, autoReloadType)
          }
          DefaultAutoReloadType.EP_NAME.forEachExtensionSafe {
            put(it.systemId.id, autoReloadType)
          }
        }
      )
  }

  companion object {

    @JvmStatic
    @ApiStatus.Internal
    fun getInstance(project: Project): AutoImportProjectTrackerSettings =
      ExternalSystemProjectTrackerSettings.getInstance(project) as AutoImportProjectTrackerSettings
  }
}
