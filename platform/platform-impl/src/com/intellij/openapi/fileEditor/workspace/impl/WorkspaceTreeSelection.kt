// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The last selection that a tree of the workspace reported. */
internal class WorkspaceTreeSelection<T : Any>(private val projectOf: (T) -> Project) {
  private val state = MutableStateFlow<T?>(null)

  val flow: StateFlow<T?> = state.asStateFlow()

  /** Takes [value] of the tree of [project]. A value that is not `null` wins. A `null` clears only a value of [project]. */
  fun report(project: Project, value: T?) {
    state.update { current ->
      when {
        value != null -> value
        current != null && projectOf(current) === project -> null
        else -> current
      }
    }
  }

  /** Takes [value] of the tree that the frame shows now, also a `null`. */
  fun replace(value: T?) {
    state.value = value
  }
}
