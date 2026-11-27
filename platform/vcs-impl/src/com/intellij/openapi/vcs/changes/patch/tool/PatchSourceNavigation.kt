// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.vcs.patch.shared.navigation.PatchTargets.findPatchTargetFile
import com.intellij.platform.vcs.patch.shared.navigation.PatchTargets.hunkLineTargetOffset
import com.intellij.pom.Navigatable
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock

/**
 * The Jump to Source target of a patch diff viewer: the project file of the patch at the line of the caret.
 *
 * The file is the first file of the after path of the patch, by the rules of [findPatchTargetFile]. When the after
 * path gives no file, the file is the first file of the before path. This is the case for a deleted file, and for a
 * rename that is not applied. The navigation resolves the file once, in a non-blocking read action, when the viewer
 * opens. Until then, and when no path resolves, the viewer has no target.
 *
 * The line rule is [hunkLineTargetOffset]. The navigation reads the text of the file when the user jumps, so it
 * finds the line in an applied and in an unapplied patch.
 */
internal class PatchSourceNavigation(private val project: Project, patch: FilePatch, parentDisposable: Disposable) {
  @Volatile
  private var targetFile: VirtualFile? = null

  init {
    val paths = listOfNotNull(patch.afterName, patch.beforeName).distinct()
    if (paths.isNotEmpty()) {
      ReadAction.nonBlocking { targetFile = paths.firstNotNullOfOrNull { findPatchTargetFile(project, it) }?.virtualFile }
        .expireWith(parentDisposable)
        .submit(AppExecutorUtil.getAppExecutorService())
    }
  }

  /**
   * Returns the target of [line] of the viewer [document], or null when the file is not known.
   * [lines] are the 0-based candidate lines of the file for [hunkLineTargetOffset], the preferred line first.
   */
  @RequiresEdt
  fun navigatable(document: Document, line: Int, lines: List<Int>): Navigatable? {
    val file = targetFile ?: return null
    if (line >= document.lineCount) return null
    val content = document.immutableCharSequence.subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line))
    return HunkLineNavigatable(project, file, lines, content.toString())
  }
}

private class HunkLineNavigatable(
  private val project: Project,
  private val file: VirtualFile,
  private val lines: List<Int>,
  private val content: String,
) : Navigatable {
  override fun canNavigate(): Boolean = file.isValid

  override fun canNavigateToSource(): Boolean = canNavigate()

  @RequiresReadLock
  @RequiresBackgroundThread
  override fun navigationRequest(): NavigationRequest? {
    if (!file.isValid) return null
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return null
    return NavigationRequest.sourceNavigationRequest(project, file, hunkLineTargetOffset(document, lines, content))
  }
}
