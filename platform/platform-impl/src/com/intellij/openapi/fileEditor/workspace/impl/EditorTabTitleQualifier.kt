// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.lang.LangBundle
import com.intellij.openapi.util.NlsContexts

/**
 * Gives the project name to each tab whose title the tab of another project shows too.
 * Each other tab keeps its base title.
 * A tab with no project name also keeps its base title.
 */
internal fun <T> qualifyTabTitles(
  tabs: Collection<T>,
  baseTitle: (T) -> @NlsContexts.TabTitle String,
  projectKey: (T) -> Any,
  projectName: (T) -> String?,
): Map<T, @NlsContexts.TabTitle String> {
  val result = LinkedHashMap<T, String>(tabs.size)
  for ((title, group) in tabs.groupBy(baseTitle)) {
    val qualify = group.distinctBy(projectKey).size > 1
    for (tab in group) {
      val name = if (qualify) projectName(tab) else null
      result[tab] = if (name == null) title else LangBundle.message("editor.tab.title.qualified", name, title)
    }
  }
  return result
}
