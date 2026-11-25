// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.vfs.VirtualFile
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet

/** The recent pairs of a file and a window in one tree. */
internal class SelectionHistory {
  private val history: ObjectLinkedOpenHashSet<kotlin.Pair<VirtualFile, EditorWindow>> = ObjectLinkedOpenHashSet<kotlin.Pair<VirtualFile, EditorWindow>>()

  @Synchronized
  fun addRecord(entry: kotlin.Pair<VirtualFile, EditorWindow>) {
    history.addAndMoveToFirst(entry)
  }

  @Synchronized
  fun removeRecord(file: VirtualFile, window: EditorWindow) {
    history.remove(file to window)
  }

  @Synchronized
  fun getHistory(): Collection<kotlin.Pair<VirtualFile, EditorWindow>> {
    val copy = LinkedHashSet<kotlin.Pair<VirtualFile, EditorWindow>>()
    var modified = false
    for (pair in history) {
      val editorWindow = pair.second
      if (editorWindow.files().none()) {
        editorWindow.owner.windows().firstOrNull()?.takeIf { it.files().any() }?.let {
          copy.add(pair.first to it)
        }
        modified = true
      }
      else {
        copy.add(pair)
      }
    }
    if (modified) {
      history.clear()
      history.addAll(copy)
    }
    return copy
  }
}
