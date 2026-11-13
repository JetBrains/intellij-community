// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.search

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.project.Project
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.providers.SeTabAwareItemsProviderFactory
import com.intellij.vcs.git.SeGitProviderIdUtils

/** The All tab and the Git tab show different types, so the factory makes one [SeGitItemsProvider] per tab. */
internal class SeGitProviderFactory : SeTabAwareItemsProviderFactory {
  override val id: String
    get() = SeGitProviderIdUtils.GIT_OBJECTS_ID

  override suspend fun getItemsProvider(project: Project?, dataContext: DataContext, isAllTab: Boolean): SeItemsProvider? =
    project?.let { SeGitItemsProvider(it, isAllTab) }
}
