// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.psi.tree.IReparseableChildrenElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The stop of a range reparse of [IReparseableChildrenElementType], as a builder asks it at each safe point.
 * Each [IReparseableChildrenElementType.ChildrenReparse] of the IDE implements it.
 */
@ApiStatus.Internal
interface ChildrenReparseStop : IReparseableChildrenElementType.ChildrenReparse {
  /**
   * Returns true if the parse must end at the safe point at [offset] in the new text of the range.
   * This is the case when the offset is after the change, and an old child that is a safe point starts there.
   */
  fun isStopAt(offset: Int): Boolean
}
