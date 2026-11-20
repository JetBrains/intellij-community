// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import com.intellij.execution.filters.Filter
import com.intellij.openapi.project.Project
import com.intellij.terminal.backend.hyperlinks.TerminalInvisibleHyperlinkFilterProvider
import org.jetbrains.plugins.terminal.hyperlinks.filter.TerminalFilterScope

/**
 * Makes a commit hash in the terminal output a link to the VCS Log.
 *
 * The link is invisible: it shows only under the mouse pointer. The filter runs only for the hovered line, on a
 * background thread.
 */
internal class TerminalCommitHashFilterProvider : TerminalInvisibleHyperlinkFilterProvider() {
  override fun getTerminalFilters(project: Project, scope: TerminalFilterScope): List<Filter> {
    return listOf(TerminalCommitHashFilter(project, scope.filterContext))
  }
}
