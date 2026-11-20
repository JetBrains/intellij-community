// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import com.intellij.execution.filters.Filter
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.terminal.backend.hyperlinks.filter.asNioPathOrNull
import com.intellij.vcs.log.impl.VcsCommitHashNavigator
import com.intellij.vcs.log.impl.VcsCommitRoots
import com.intellij.vcs.log.impl.VcsLogHashStatus
import com.intellij.vcs.log.impl.VcsProjectLog
import com.intellij.vcs.log.impl.findCommitRoots
import com.intellij.vcs.log.impl.getHashStatus
import com.intellij.vcsUtil.VcsUtil
import org.jetbrains.plugins.terminal.hyperlinks.filter.TerminalHyperlinkFilterContext

/** The length of a SHA-1 hash. A longer word is a link only when a loaded log takes it as a full hash. */
private const val SHA1_HASH_LENGTH = 40

/**
 * Links each word of [TerminalCommitHashShape.find] in a line that a root of [findCommitRoots] can hold. The working
 * directory of the terminal is the context of [findCommitRoots].
 *
 * A full hash gets a link only when the log storage holds it, or when the log is not loaded yet. A log whose graph
 * data is not full counts as not loaded. A word longer than 40 digits gets a link only when a loaded log holds it as a
 * full hash. A short hash gets a link by its shape alone. A line without a hash shape costs one scan of its characters.
 *
 * The click runs [VcsCommitHashNavigator.showCommit]. It shows the commit, or reports that no log holds the commit
 * or that the log cannot show it.
 */
internal class TerminalCommitHashFilter(
  private val project: Project,
  private val context: TerminalHyperlinkFilterContext?,
) : Filter {
  override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
    val ranges = TerminalCommitHashShape.find(line)
    if (ranges.isEmpty()) return null

    val workingDirectory = context?.currentWorkingDirectory?.asNioPathOrNull()?.let { VcsUtil.getFilePath(it.normalize(), true) }
    val commitRoots = findCommitRoots(project, workingDirectory)
    if (commitRoots.isEmpty()) return null

    val lineStart = entireLength - line.length
    val items = ranges.mapNotNull { range ->
      filterResultItem(range, workingDirectory, commitRoots, line, lineStart)
    }
    return if (items.isEmpty()) null else Filter.Result(items)
  }

  private fun filterResultItem(
    range: IntRange,
    workingDirectory: FilePath?,
    commitRoots: List<VcsCommitRoots>,
    line: String,
    lineStart: Int,
  ): Filter.ResultItem? {
    val hash = line.substring(range)
    if (commitRoots.none { it.mayHoldCommit(hash) }) return null

    val resultItem = Filter.ResultItem(
      /* highlightStartOffset = */ lineStart + range.first,
      /* highlightEndOffset = */ lineStart + range.last + 1,
      /* hyperlinkInfo = */ TerminalCommitHashHyperlinkInfo(hash, workingDirectory)
    )
    resultItem.isInvisibleLink = true

    return resultItem
  }
}

/**
 * Returns false when the loaded log of the project shows that no root holds [hash], see [getHashStatus].
 * A short hash gives true. A log that is not loaded gives true too.
 * A word longer than [SHA1_HASH_LENGTH] digits gives true only when a loaded log holds it as a full hash.
 */
private fun VcsCommitRoots.mayHoldCommit(hash: String): Boolean {
  return when (VcsProjectLog.getInstance(project).getHashStatus(roots, hash)) {
    VcsLogHashStatus.PRESENT -> true
    VcsLogHashStatus.ABSENT -> false
    VcsLogHashStatus.PREFIX, VcsLogHashStatus.UNKNOWN -> hash.length <= SHA1_HASH_LENGTH
  }
}
