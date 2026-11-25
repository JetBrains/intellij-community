// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import kotlinx.coroutines.CoroutineScope

// FIXME[khb]: per-project workaround, will be removed
//  The future form: the tree creates `EditorsSplitters(tree = this, isMainTree = true, coroutineScope)`, and this file goes.
/**
 * Creates the splitters of a manager.
 *
 * This seam is temporary and exists only for the transition to the one tree of the workspace.
 * Inline it when the transition ends.
 */
internal fun createEditorsSplitters(manager: FileEditorManagerImpl, coroutineScope: CoroutineScope): EditorsSplitters {
  return EditorsSplitters(manager = manager, coroutineScope = coroutineScope)
}
