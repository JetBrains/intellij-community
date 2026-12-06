// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
@Service(Service.Level.APP)
@State(name = "GitLabSettings", storages = [Storage("gitlab.xml")], category = SettingsCategory.TOOLS)
class GitLabSettings : SerializablePersistentStateComponent<GitLabSettings.State>(State()) {
  @Serializable
  data class State(
    val isAutomaticallyMarkAsViewed: Boolean = false,
    val isCloneGitUsingSsh: Boolean = false,
  )

  var isAutomaticallyMarkAsViewed: Boolean
    get() = state.isAutomaticallyMarkAsViewed
    set(value) {
      updateState { it.copy(isAutomaticallyMarkAsViewed = value) }
    }

  var isCloneGitUsingSsh: Boolean
    get() = state.isCloneGitUsingSsh
    set(value) {
      updateState { it.copy(isCloneGitUsingSsh = value) }
    }

  companion object {
    fun getInstance(): GitLabSettings = ApplicationManager.getApplication().service<GitLabSettings>()
  }
}
