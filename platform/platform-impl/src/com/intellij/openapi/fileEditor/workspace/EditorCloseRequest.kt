// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus

/** The tabs to close and the purpose of the close. */
@ApiStatus.Internal
sealed interface EditorCloseRequest {
  val purpose: EditorClosePurpose

  /** Each tab of each composite. The close keeps an empty window for the refill. */
  class Composites(
    val composites: Collection<EditorComposite>,
    override val purpose: EditorClosePurpose,
    val moveFocus: Boolean = true,
  ) : EditorCloseRequest

  /** Each tab of [file]. The close keeps an empty window for the refill. */
  class File(
    val file: VirtualFile,
    override val purpose: EditorClosePurpose,
    val moveFocus: Boolean = true,
  ) : EditorCloseRequest

  /** Each tab. */
  class All(override val purpose: EditorClosePurpose) : EditorCloseRequest
}
