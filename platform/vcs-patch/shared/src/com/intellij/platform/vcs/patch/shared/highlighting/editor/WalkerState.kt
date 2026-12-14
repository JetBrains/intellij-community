// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.parser.PatchStructureState
import com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker

/**
 * The state of the structure walk at the start of a segment.
 * [lexerState] is the [PatchLexer] state, and [structure] is the state of the [PatchStructureTracker].
 */
internal data class WalkerState(
  val lexerState: Int,
  val structure: PatchStructureState,
) {
  companion object {
    val INITIAL: WalkerState = WalkerState(0, PatchStructureState.INITIAL)

    /** Returns the state of the arguments. It is [previous] when they are equal, so equal neighbors share one instance. */
    fun of(lexerState: Int, structure: PatchStructureState, previous: WalkerState?): WalkerState {
      val state = WalkerState(lexerState, structure)
      return if (state == previous) previous else state
    }
  }
}
