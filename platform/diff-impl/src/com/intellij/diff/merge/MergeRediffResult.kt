// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.merge

import com.intellij.diff.tools.util.DiffNotifications
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

/**
 * The result of a rediff of a merge: the merge diff data, or the [Failure] that stopped the rediff.
 */
@ApiStatus.Internal
sealed interface MergeRediffResult {
  data class Success(val data: MergeDiffData) : MergeRediffResult

  /** A failure that the rediff returns instead of an exception. */
  sealed interface Failure : MergeRediffResult

  /** The diff is too big to compute. */
  data object TooBig : Failure

  /** The output is read-only, so the merge model cannot write the base into it. */
  data object ReadOnlyOutput : Failure
}

/** Returns the notification that the merge viewer shows instead of the changes after the [failure]. */
internal fun createRediffFailureNotification(failure: MergeRediffResult.Failure): JComponent = when (failure) {
  MergeRediffResult.TooBig -> DiffNotifications.createDiffTooBig()
  MergeRediffResult.ReadOnlyOutput -> DiffNotifications.createReadOnlyFile()
}
