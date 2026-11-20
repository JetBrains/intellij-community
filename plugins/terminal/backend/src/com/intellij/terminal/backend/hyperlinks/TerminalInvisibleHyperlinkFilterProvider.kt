// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.hyperlinks

import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.InvisibleHyperlinkFilterProvider
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.hyperlinks.filter.TerminalFilterScope

/**
 * Provides filters for the hovered terminal output line.
 *
 * The provider contributes nothing outside the terminal.
 */
@ApiStatus.Internal
abstract class TerminalInvisibleHyperlinkFilterProvider : InvisibleHyperlinkFilterProvider {
  final override fun getFilters(project: Project, scope: GlobalSearchScope): List<Filter> {
    if (scope !is TerminalFilterScope) return emptyList()
    return getTerminalFilters(project, scope)
  }

  /** Returns the filters for the hovered line of the terminal of [scope]. */
  protected abstract fun getTerminalFilters(project: Project, scope: TerminalFilterScope): List<Filter>
}
