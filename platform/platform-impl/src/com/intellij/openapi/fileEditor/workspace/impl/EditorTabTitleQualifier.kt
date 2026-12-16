// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe

/**
 * Gives the project name as the qualifier of each tab whose title the tab of another project shows too.
 * Each other tab gets `null`.
 * A tab with no project name also gets `null`.
 */
internal fun <T> tabTitleQualifiers(
  tabs: Collection<T>,
  baseTitle: (T) -> @NlsContexts.TabTitle String,
  projectKey: (T) -> Any,
  projectName: (T) -> @NlsSafe String?,
): Map<T, @NlsSafe String?> {
  val result = LinkedHashMap<T, String?>(tabs.size)
  for (group in tabs.groupBy(baseTitle).values) {
    val qualify = group.distinctBy(projectKey).size > 1
    for (tab in group) {
      result[tab] = if (qualify) projectName(tab) else null
    }
  }
  return result
}
