// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.searchEverywhere

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.backend.providers.navigation.SeNavigationItem
import com.intellij.platform.searchEverywhere.providers.SeEverywhereFilterImpl
import com.intellij.pom.Navigatable
import com.intellij.psi.search.ProjectScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.Nls
import org.jetbrains.yaml.YAMLBundle
import org.jetbrains.yaml.navigation.YAMLKeyNavigationItem
import org.jetbrains.yaml.navigation.findYamlFilesWithKey
import org.jetbrains.yaml.navigation.findYamlKeyNavigationItems

/**
 * Finds the YAML keys of [project] that contain the query, and navigates to the selected key.
 *
 * The "everywhere" state of [SeParams] selects the scope: the project files, or the project with its libraries.
 * One read action finds the files, and one read action per file finds its keys.
 * In dumb mode the provider finds nothing, because the search reads an index.
 */
@Internal
class SeYAMLKeysProvider(private val project: Project) : SeItemsProvider {
  override val id: String get() = SeYAMLKeysProviderIdUtils.YAML_ID
  override val displayName: @Nls String get() = YAMLBundle.message("YAMLKeysSearchEverywhereContributor.group.name")

  override suspend fun collectItems(params: SeParams, collector: SeItemsProvider.Collector) {
    val pattern = params.inputQuery
    if (pattern.isEmpty()) return
    val isEverywhere = SeEverywhereFilterImpl.isEverywhere(params.filter) ?: false

    val files = readAction {
      if (DumbService.isDumb(project)) return@readAction emptyList()
      val scope = if (isEverywhere) ProjectScope.getAllScope(project) else ProjectScope.getProjectScope(project)
      findYamlFilesWithKey(pattern, scope, project)
    }
    for (file in files) {
      val items = readAction { findYamlKeyNavigationItems(pattern, file, project) }
      for (item in items) {
        if (!collector.put(SeNavigationItem(item, weight = 0, extendedInfo = null, isMultiSelectionSupported = false))) return
      }
    }
  }

  override suspend fun itemSelected(item: SeItem, modifiers: Int, searchText: String): Boolean {
    val key = keyOf(item) ?: return false
    withContext(Dispatchers.EDT) {
      key.navigate(true)
    }
    return true
  }

  override suspend fun canBeShownInFindResults(): Boolean = true

  override fun addDataForItem(item: SeItem, sink: DataSink) {
    val key = keyOf(item) ?: return
    sink[CommonDataKeys.NAVIGATABLE] = key
    sink[CommonDataKeys.VIRTUAL_FILE] = key.file
  }

  override fun getVirtualFileForItem(item: SeItem): VirtualFile? = keyOf(item)?.file

  override fun getNavigatableForItem(item: SeItem): Navigatable? = keyOf(item)

  override fun dispose() {}

  private fun keyOf(item: SeItem): YAMLKeyNavigationItem? = (item as? SeNavigationItem)?.rawObject as? YAMLKeyNavigationItem
}
