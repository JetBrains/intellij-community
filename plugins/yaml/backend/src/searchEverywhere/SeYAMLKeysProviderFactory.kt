// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.searchEverywhere

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.project.Project
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeItemsProviderFactory
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Creates [SeYAMLKeysProvider]. A session without a project has no YAML keys.
 */
@Internal
class SeYAMLKeysProviderFactory : SeItemsProviderFactory {
  override val id: String get() = SeYAMLKeysProviderIdUtils.YAML_ID

  override suspend fun getItemsProvider(project: Project?, dataContext: DataContext): SeItemsProvider? {
    if (project == null) return null
    return SeYAMLKeysProvider(project)
  }
}
