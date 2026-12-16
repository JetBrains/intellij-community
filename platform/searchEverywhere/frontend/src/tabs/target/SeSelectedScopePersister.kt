// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.tabs.target

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.scopes.SearchScopeData
import com.intellij.platform.scopes.SearchScopesInfo
import com.intellij.platform.searchEverywhere.providers.SeLog
import org.jetbrains.annotations.ApiStatus

/**
 * Keeps the scope that the user selects in one tab, between the popups and between the IDE runs.
 *
 * The persister saves the scope name, because a scope id is valid only in one scope list.
 * [scopesInfo] turns the saved name back into a scope of the current popup.
 */
@ApiStatus.Internal
class SeSelectedScopePersister private constructor(
  private val project: Project,
  private val tabId: String,
  private val scopesInfo: SearchScopesInfo,
) {
  private val persistedScopeKey: String = "SearchEverywhere.PersistedScope.$tabId"
  private val scopePersistentStorage: PropertiesComponent get() = PropertiesComponent.getInstance(project)

  /** Saves the name of the scope [scopeId]. An id that [scopesInfo] does not know removes the saved name. */
  fun persist(scopeId: String?) {
    val scopeName = scopesInfo.scopes.firstOrNull { it.scopeId == scopeId }?.name
    SeLog.log(SeLog.SCOPE) { "Persisting scope with name: $scopeName for tab: $tabId" }

    scopePersistentStorage.setValue(persistedScopeKey, scopeName)
  }

  /** The scope with the saved name, or null when no name is saved or [scopesInfo] has no scope with it. */
  fun getScope(): SearchScopeData? {
    @NlsSafe
    val scopeName: String? = scopePersistentStorage.getValue(persistedScopeKey)
    SeLog.log(SeLog.SCOPE) { "Retrieving persisted scope with name: $scopeName for tab: $tabId" }

    scopeName ?: return null
    return scopesInfo.scopes.firstOrNull { it.name == scopeName }
  }

  companion object {
    /** Creates the storage of the tab [tabId], or returns null when there is no project or no scope list. */
    fun create(project: Project?, tabId: String, scopesInfo: SearchScopesInfo?): SeSelectedScopePersister? {
      project ?: return null
      scopesInfo ?: return null

      return SeSelectedScopePersister(project, tabId, scopesInfo)
    }
  }
}
