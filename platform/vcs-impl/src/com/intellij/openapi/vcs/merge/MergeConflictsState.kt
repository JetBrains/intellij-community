// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diff.merge.MergeRequest
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VirtualFile

/**
 * A snapshot of the conflicts of [MultipleFileMergeDialog]. [MultipleFileMergeModel] publishes a new snapshot after each change.
 *
 * @property files all the files of the dialog, in the order of the dialog, also the processed ones.
 * @property autoResolve the progress and the result of Resolve All Simple Conflicts.
 * @property isOperationRunning true while an operation of the model runs. The model runs one operation at a time.
 * @property mergeRequestToShow the merge request that the merge viewer shows, or null. The running operation waits until the viewer
 *   closes.
 * @property message the message for the user, or null.
 * @property isGroupedByDirectory true when the table groups the files by their directories. The operations take the files in the order
 *   of the table.
 *
 * Each derived value walks all the files, and an operation publishes a state for each step of each file. So a state computes a derived
 * value only when something reads it.
 */
internal data class MergeConflictsState(
  val files: List<ConflictFileState>,
  val autoResolve: AutoResolveState = AutoResolveState.NotStarted,
  val isOperationRunning: Boolean = false,
  val mergeRequestToShow: MergeRequest? = null,
  val message: MergeConflictsMessage? = null,
  val isGroupedByDirectory: Boolean = false,
) {
  private val filesByVirtualFile: Map<VirtualFile, ConflictFileState> by lazy { files.associateBy { it.file } }

  val unprocessedFiles: List<ConflictFileState> by lazy { files.filterNot { it.isProcessed } }

  /** The files that the merge session resolved, in the order of the dialog. */
  val processedFiles: List<VirtualFile> by lazy { files.filter { it.isProcessed }.map { it.file } }

  /** True when each file that waits for a resolution has a merge model without unresolved changes. */
  val areUnprocessedFilesResolved: Boolean by lazy { unprocessedFiles.all { it.isResolved } }

  /** True when each file that waits for a resolution is resolved, and the user saw it in the merge viewer. */
  val areUnprocessedFilesResolvedAndReviewed: Boolean by lazy { unprocessedFiles.all { it.isResolved && it.changes?.isReviewed == true } }

  /** True when a file has some resolved changes and some unresolved changes. Closing the dialog then loses work. */
  val hasPartiallyResolvedFiles: Boolean by lazy {
    files.any { val changes = it.changes; changes != null && changes.resolved > 0 && changes.unresolved > 0 }
  }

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

/**
 * @property hasAutoResolvableChanges true when Resolve All Simple Conflicts can resolve a change of the file.
 */
internal data class MergeChangesState(
  val all: Int,
  val resolved: Int,
  val resolvedConflicts: Int,
  val hasAutoResolvableChanges: Boolean,
  val isReviewed: Boolean,
) {
  val unresolved: Int = all - resolved
}

/**
 * The progress and the result of Resolve All Simple Conflicts.
 */
internal sealed interface AutoResolveState {
  data object NotStarted : AutoResolveState

  data object Running : AutoResolveState

  /**
   * @property resolvedChanges the changes that this run resolved.
   * @property unresolvedChanges the changes that stay unresolved after this run.
   * @property canRunAgain true when a new run can resolve more changes, although no merge model has a simple conflict left. This is the
   *   case after a cancellation, a load error or a revert.
   */
  data class Finished(
    val resolvedChanges: Int,
    val unresolvedChanges: Int,
    val filesWithUnresolvedChanges: Int,
    val canRunAgain: Boolean,
  ) : AutoResolveState

  val hasStarted: Boolean
    get() = when (this) {
      NotStarted -> false
      Running, is Finished -> true
    }

  fun allowingRunAgain(): AutoResolveState = when (this) {
    NotStarted, Running -> this
    is Finished -> copy(canRunAgain = true)
  }
}

/**
 * A message for the user from an operation of [MultipleFileMergeModel].
 */
internal sealed interface MergeConflictsMessage {
  /**
   * The merge provider could not load the revisions of the [file]. The [details] are the text of the VCS, which the IDE cannot localize.
   */
  data class RevisionsNotLoaded(val file: VirtualFile, val details: @NlsSafe String?) : MergeConflictsMessage

  /**
   * The merge session could not accept a side for the [files]. The [details] are the text of the VCS, which the IDE cannot localize.
   */
  data class SideNotAccepted(val files: List<VirtualFile>, val details: @NlsSafe String?) : MergeConflictsMessage

  /** The [file] is too big to load. */
  data class FileTooBig(val file: VirtualFile) : MergeConflictsMessage

  /** The [file] cannot be read into a merge request. */
  data class CannotReadFile(val file: VirtualFile) : MergeConflictsMessage

  /** The [file] is read-only, so its conflicts cannot be resolved. */
  data class ReadOnlyFile(val file: VirtualFile) : MergeConflictsMessage

  /** The content of the accepted side cannot be written into the [file]. */
  data class CannotWriteFile(val file: VirtualFile) : MergeConflictsMessage
}
