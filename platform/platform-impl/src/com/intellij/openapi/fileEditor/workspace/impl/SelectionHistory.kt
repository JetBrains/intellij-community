// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet

/** The most recent selections in one tree. Two projects can show the same file in the same window. */
internal class SelectionHistory {
  data class Entry(val project: Project, val file: VirtualFile, val window: EditorWindow)

  private val history = ObjectLinkedOpenHashSet<Entry>()

  @Synchronized
  fun addRecord(entry: Entry) {
    history.addAndMoveToFirst(entry)
  }

  @Synchronized
  fun removeRecord(project: Project, file: VirtualFile, window: EditorWindow) {
    history.remove(Entry(project, file, window))
  }

  @Synchronized
  fun getHistory(): Collection<Entry> {
    val copy = LinkedHashSet<Entry>()
    var modified = false
    for (entry in history) {
      val editorWindow = entry.window
      if (editorWindow.files().none()) {
        editorWindow.owner.windows().firstOrNull()?.takeIf { it.files().any() }?.let {
          copy.add(entry.copy(window = it))
        }
        modified = true
      }
      else {
        copy.add(entry)
      }
    }
    if (modified) {
      history.clear()
      history.addAll(copy)
    }
    return copy
  }
}
