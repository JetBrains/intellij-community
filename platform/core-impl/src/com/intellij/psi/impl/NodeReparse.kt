// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.lang.ASTNode
import com.intellij.psi.tree.IReparseableChildrenElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The result of the node reparse and of the range reparse in [BlockSupportImpl.reparseIncrementally].
 */
@ApiStatus.Internal
sealed interface NodeReparse {

  /** The node reparse replaces [oldNode] with [newNode]. */
  open class Replaced internal constructor(
    val oldNode: ASTNode,
    val newNode: ASTNode,
  ) : NodeReparse

  /**
   * The range reparse of [IReparseableChildrenElementType] replaces the children [firstOldChild]..[lastOldChild] of [oldNode]
   * with the children [firstNewChild]..[lastNewChild] of [newNode]. The new range is empty when [firstNewChild] is null.
   */
  class RangeReplaced internal constructor(
    oldNode: ASTNode,
    newNode: ASTNode,
    val firstOldChild: ASTNode,
    val lastOldChild: ASTNode,
    val firstNewChild: ASTNode?,
    val lastNewChild: ASTNode?,
  ) : Replaced(oldNode, newNode)

  /** The node reparse failed, and the walk stops. It never leaves [BlockSupportImpl.reparseIncrementally]. */
  object Stop : NodeReparse
}
