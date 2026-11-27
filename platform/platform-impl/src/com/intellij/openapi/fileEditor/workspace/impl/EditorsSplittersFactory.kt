// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import kotlinx.coroutines.CoroutineScope

/**
 * Creates the main splitters of [tree].
 *
 * This seam is temporary and exists only for the transition to the one tree of the workspace.
 * Inline it when the transition ends.
 */
internal fun createEditorsSplitters(tree: ProjectEditorTree, coroutineScope: CoroutineScope): EditorsSplitters {
  return EditorsSplitters(tree = tree, isMainTree = true, coroutineScope = coroutineScope)
}
