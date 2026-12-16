// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.tabs.target

import com.intellij.ide.actions.searcheverywhere.PersistentSearchEverywhereContributorFilter
import com.intellij.ide.actions.searcheverywhere.PreviewAction
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereFiltersAction
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.project.Project
import com.intellij.platform.scopes.SearchScopesInfo
import com.intellij.platform.searchEverywhere.SeTypeFilterKeys
import com.intellij.platform.searchEverywhere.frontend.SeTabsCustomizer
import com.intellij.platform.searchEverywhere.frontend.tabs.utils.SeFilterEditorBase
import com.intellij.platform.searchEverywhere.frontend.tabs.utils.SeTypeVisibilityStateHolder
import com.intellij.platform.searchEverywhere.providers.target.SeTargetsFilter
import com.intellij.platform.searchEverywhere.providers.target.SeTypeVisibilityStatePresentation
import org.jetbrains.annotations.ApiStatus.Internal

@Internal
class SeTargetsFilterEditor private constructor(
  tabId: String,
  private val scopesInfo: SearchScopesInfo?,
  typeVisibilityStates: List<SeTypeVisibilityStatePresentation>?,
  private val hasPreviewAction: Boolean,
  private val selectedScopePersister: SeSelectedScopePersister?,
  private val typeFilterKey: String,
) : SeFilterEditorBase<SeTargetsFilter>( run {
  val selectedScopeId = selectedScopePersister?.getScope()?.scopeId ?: scopesInfo?.selectedScopeId

  val actualHiddenTypes = if (SeTabsCustomizer.getInstance().isTypeFilterEnabled(tabId)) {
    mapOf(typeFilterKey to hiddenTypes(typeVisibilityStates).orEmpty())
  }
  else {
    emptyMap()
  }

  SeTargetsFilter(selectedScopeId,
                  selectedScopeId != scopesInfo?.everywhereScopeId,
                  actualHiddenTypes)
}
) {
  constructor(
    project: Project?,
    tabId: String,
    scopesInfo: SearchScopesInfo?,
    typeVisibilityStates: List<SeTypeVisibilityStatePresentation>?,
    hasPreviewAction: Boolean,
    persistScopeIfAvailable: Boolean = false,
    /**
     * The key of the one type filter this editor shows.
     *
     * A provider that shows one filter leaves the default, and so does this editor. An editor for a
     * provider with several filters names each one instead.
     */
    typeFilterKey: String = SeTypeFilterKeys.DEFAULT,
  ) : this(tabId,
           scopesInfo,
           typeVisibilityStates,
           hasPreviewAction,
           if (persistScopeIfAvailable) SeSelectedScopePersister.create(project, tabId, scopesInfo) else null,
           typeFilterKey)

  private val isTypeFilterEnabled = SeTabsCustomizer.getInstance().isTypeFilterEnabled(tabId)

  private val updateFilterValueWithVisibilityStates = {
    filterValue = filterValue.cloneWith(typeFilterKey, hiddenTypes(visibilityStateHolder?.elements).orEmpty())
  }

  private val visibilityStateHolder: SeTypeVisibilityStateHolder? =
    typeVisibilityStates?.takeIf { isTypeFilterEnabled && it.isNotEmpty() }?.let {
      SeTypeVisibilityStateHolder(it, updateFilterValueWithVisibilityStates)
    }

  private val scopeFilterAction: AnAction? = scopesInfo?.let {
    SeScopeChooserActionProvider(scopesInfo,
                                 selectedScopePersister?.getScope()?.scopeId ?: scopesInfo.selectedScopeId,
                                 onPersistScope = {
                                   selectedScopePersister?.persist(it)
                                 },
                                 onSelectedScopeChanged = { scopeId, isAutoToggleEnabled ->
                                   filterValue = filterValue.cloneWith(scopeId, isAutoToggleEnabled)
                                 }).getAction()
  }

  override fun getHeaderActions(): List<AnAction> = listOfNotNull(getScopeFilterAction(),
                                                                  if (hasPreviewAction) PreviewAction() else null,
                                                                  getTypeFilterAction())

  private fun getScopeFilterAction(): AnAction? {
    return scopeFilterAction
  }

  private fun getTypeFilterAction(): AnAction? {
    if (visibilityStateHolder == null) return null

    val persistentFilter = PersistentSearchEverywhereContributorFilter(visibilityStateHolder.elements,
                                                                       visibilityStateHolder,
                                                                       { it.name },
                                                                       { it.iconId?.icon() })
    return SearchEverywhereFiltersAction(persistentFilter, updateFilterValueWithVisibilityStates)
  }

  companion object {
    private fun hiddenTypes(all: List<SeTypeVisibilityStatePresentation>?) = all?.filter { !it.isEnabled }?.map { it.name }
  }
}
