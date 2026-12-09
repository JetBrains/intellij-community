// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.Property
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus.Internal

@Service(Service.Level.PROJECT)
@State(name = "ProjectColorInfo", storages = [(Storage(StoragePathMacros.WORKSPACE_FILE))], reportStatistic = false)
internal class ProjectColorInfoManager : SerializablePersistentStateComponent<ProjectColorInfo>(ProjectColorInfo()) {
  companion object {
    fun getInstance(project: Project): ProjectColorInfoManager = project.service()
  }

  var customColor: String?
    get() = state.customColor
    set(value) {
      updateState {
        it.copy(customColor = value)
      }
    }

  var associatedIndex: Int?
    get() = state.associatedIndex
    set(value) {
      updateState {
        it.copy(associatedIndex = value)
      }
    }

  var fromUser: Boolean?
    get() = state.fromUser
    set(value) {
      updateState {
        it.copy(fromUser = value)
      }
    }

  /**
   * Replaces the state with [next] only if the state is still [expected].
   *
   * Each setter and [loadState] put a new state object, also for equal values.
   * So any change after the read of [expected] makes this call return `false`.
   */
  fun compareAndSetState(expected: ProjectColorInfo, next: ProjectColorInfo): Boolean {
    if (state !== expected) return false
    var applied = false
    updateState { current ->
      applied = current === expected
      if (applied) next else current
    }
    return applied
  }

  val recentProjectColorInfo: RecentProjectColorInfo get() = RecentProjectColorInfo().also {
    it.customColor = this.customColor
    it.associatedIndex = this.associatedIndex ?: -1
  }
}

@Serializable
internal data class ProjectColorInfo(val customColor: String? = null,
                                     val associatedIndex: Int? = null,
                                     val fromUser: Boolean? = null)

@Internal
@Property(style = Property.Style.ATTRIBUTE)
class RecentProjectColorInfo : BaseState() {
  var customColor: String? by string("")
  var associatedIndex: Int by property(-1)
}