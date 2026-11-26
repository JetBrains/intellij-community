// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting.ui

import com.intellij.collaboration.ui.Either
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
enum class ResolveConflictsMethod {
  REBASE,
  MERGE;
}

@ApiStatus.Experimental
interface ResolveConflictsLocallyViewModel<Error : Any> {
  /**
   * Whether there are conflicts that need to be resolved before merging.
   *
   * If the value is `null`, there is a check currently in progress or there is something
   * else preventing us from knowing whether there are conflicts.
   */
  val hasConflicts: StateFlow<Boolean?>

  val requestOrError: StateFlow<Either<Error, ResolveConflictsLocallyCoordinates>>

  val isBusy: StateFlow<Boolean>

  fun performResolveConflicts(chooseMethod: suspend () -> ResolveConflictsMethod?)
}