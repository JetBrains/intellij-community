// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.openapi.vfs.VirtualFile

/**
 * A snapshot of the conflicts of [MultipleFileMergeDialog]. [MultipleFileMergeModel] publishes a new snapshot after each change.
 *
 * @property files all the files of the dialog, in the order of the dialog, also the processed ones.
 */
internal data class MergeConflictsState(val files: List<ConflictFileState>) {
  private val filesByVirtualFile: Map<VirtualFile, ConflictFileState> = files.associateBy { it.file }

  val unprocessedFiles: List<ConflictFileState> = files.filterNot { it.isProcessed }

  /** True when each file that waits for a resolution has a merge model without unresolved changes. */
  val areUnprocessedFilesResolved: Boolean = unprocessedFiles.all { it.isResolved }

  /** True when each file that waits for a resolution is resolved, and the user saw it in the merge viewer. */
  val areUnprocessedFilesResolvedAndReviewed: Boolean = unprocessedFiles.all { it.isResolved && it.changes?.isReviewed == true }

  /** True when a file has some resolved changes and some unresolved changes. Closing the dialog then loses work. */
  val hasPartiallyResolvedFiles: Boolean =
    files.any { val changes = it.changes; changes != null && changes.resolved > 0 && changes.unresolved > 0 }

  operator fun get(file: VirtualFile): ConflictFileState? = filesByVirtualFile[file]
}

/**
 * @property changes the changes of the merge model of the file, or null when the file has no merge model yet.
 */
internal data class ConflictFileState(
  val file: VirtualFile,
  val isProcessed: Boolean,
  val canMerge: Boolean,
  val canAcceptRevision: Boolean,
  val changes: MergeChangesState?,
) {
  val isResolved: Boolean = changes != null && changes.unresolved == 0
}

internal data class MergeChangesState(
  val all: Int,
  val resolved: Int,
  val resolvedConflicts: Int,
  val autoResolvable: Int,
  val isReviewed: Boolean,
) {
  val unresolved: Int = all - resolved
}
