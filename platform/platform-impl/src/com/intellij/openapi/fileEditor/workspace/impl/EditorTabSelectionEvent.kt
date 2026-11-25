// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.impl.EditorComposite
import org.jetbrains.annotations.ApiStatus

/** A change of the selected tab of a workspace, with the composite of each side. The event of [EditorTabUiListener]. */
@ApiStatus.Internal
class EditorTabSelectionEvent(
  val oldComposite: EditorComposite?,
  val oldEditorWithProvider: FileEditorWithProvider?,
  val newComposite: EditorComposite?,
  val newEditorWithProvider: FileEditorWithProvider?,
)
