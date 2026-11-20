// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.hyperlinks

import com.intellij.execution.filters.Filter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.terminal.backend.hyperlinks.filter.TerminalNioFileLookup
import com.intellij.terminal.backend.hyperlinks.filter.createTerminalGenericFileFilter
import org.jetbrains.plugins.terminal.hyperlinks.filter.TerminalFilterScope

/**
 * Provides the file path filter for the hovered terminal output line.
 *
 * Files are looked up through the NIO file system of the terminal's environment, so a
 * file does not have to be in the VFS to become a link.
 *
 * When `terminal.hyperlinks.on.hover` is off, this provider contributes nothing and
 * `TerminalGenericFileFilterProvider` applies the same filter to every output line.
 */
internal class TerminalHoverHyperlinkFilterProvider : TerminalInvisibleHyperlinkFilterProvider() {
  override fun getTerminalFilters(project: Project, scope: TerminalFilterScope): List<Filter> {
    if (!Registry.`is`("terminal.hyperlinks.on.hover", true)) return emptyList()
    return listOfNotNull(createTerminalGenericFileFilter(project, scope, TerminalNioFileLookup()))
  }
}
