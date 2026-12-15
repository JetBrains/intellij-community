// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.fileTypes.EditorHighlighterProvider
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** Gives a [PatchEditorHighlighter] to the editor of a patch file. */
internal class PatchEditorHighlighterProvider : EditorHighlighterProvider {
  override fun getEditorHighlighter(
    project: Project?,
    fileType: FileType,
    virtualFile: VirtualFile?,
    colors: EditorColorsScheme,
  ): EditorHighlighter = PatchEditorHighlighter(project, colors)
}
