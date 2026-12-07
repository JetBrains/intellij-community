// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree

import org.jetbrains.annotations.ApiStatus

/**
 * Marks a tree node that shows in place of the real nodes until they load.
 * Examples are [com.intellij.ui.LoadingNode] and a node of a cached tree presentation.
 *
 * A tree model can use such a node directly, or as the user object of a [javax.swing.tree.DefaultMutableTreeNode].
 * [com.intellij.util.ui.tree.TreeUtil.isPlaceholderNode] finds it in both cases.
 * Each new kind of such a node must implement this interface.
 */
@ApiStatus.Internal
interface PlaceholderNode
