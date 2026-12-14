// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.psi.impl.cache.impl.todo.TodoIndexEntry
import com.intellij.psi.impl.cache.impl.todo.VersionedTodoIndexer
import com.intellij.util.indexing.FileContent

/**
 * Gives no TODO items for a patch file.
 * Without it, the TODO index lexes each patch file with the editor highlighter of the patch and counts the comments of the hunk code.
 * The TODO search does not find those items, so the TODO view would show a count with no items.
 */
internal class PatchTodoIndexer : VersionedTodoIndexer() {
  override fun map(inputData: FileContent): Map<TodoIndexEntry, Int> = emptyMap()
}
