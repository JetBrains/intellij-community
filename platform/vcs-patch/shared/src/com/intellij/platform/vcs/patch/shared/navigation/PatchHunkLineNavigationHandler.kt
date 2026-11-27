// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.shared.navigation.PatchTargets.hunkLineTargetOffset
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchHunkHeader
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * Go to Declaration from a line of a unified hunk to the line of the project file.
 *
 * The path rule: the `+++ ` line above the hunk header gives the path. For `+++ /dev/null`, a deleted file, the `--- `
 * line above it gives the path. The file is the first file of the last [PatchPathReference] of the path, so the
 * dumb-mode rule of [PatchPathReferenceSet] applies.
 *
 * The line rule: the after line of a hunk line is the after start plus the context and added lines above it in the
 * hunk. The before line is the before start plus the context and removed lines above it. A start of 0 counts as 1.
 * [hunkLineTargetOffset] chooses the after line when its text equals the line content without the prefix, else the
 * before line when its text equals it, else the after line. The handler matches the text, because it does not know
 * whether the patch is applied. The fallback to the after line keeps a target when neither side matches. On the hunk
 * header, the handler takes the first context or removed line of the hunk, else its first line.
 *
 * A context hunk, a bare `@@` line and a hunk without a header line give no target: they have no [PatchHunkHeader].
 *
 * The target is a [PatchHunkLineTarget] at the offset of [hunkLineTargetOffset], not the PSI leaf there, because
 * a plain text file has one leaf for the whole text, which navigates to the file start.
 */
@ApiStatus.Internal
class PatchHunkLineNavigationHandler : GotoDeclarationHandler, DumbAware {
  @RequiresReadLock
  override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor?): Array<PsiElement>? {
    if (sourceElement == null || sourceElement.containingFile !is PatchFile) return null
    val type = sourceElement.node.elementType
    if (type != PatchTokenTypes.HUNK_HEADER && type != PatchTokenTypes.CONTEXT_LINE && type != PatchTokenTypes.ADDED_LINE &&
        type != PatchTokenTypes.REMOVED_LINE) return null
    val headerLeaf = PatchStructure.hunkHeaderOf(sourceElement) ?: return null
    val header = PatchHunkHeader.parse(headerLeaf.text) ?: return null
    val body = PatchHunkHeader.bodyOf(headerLeaf)
    val lineIndex = if (sourceElement == headerLeaf) {
      body.indexOfFirst { it.tokenType == PatchTokenTypes.CONTEXT_LINE || it.tokenType == PatchTokenTypes.REMOVED_LINE }
        .takeIf { it >= 0 } ?: 0
    }
    else {
      body.indexOfFirst { it.range.startOffset == sourceElement.textRange.startOffset }
    }
    val line = body.getOrNull(lineIndex) ?: return null
    val file = targetFileOf(headerLeaf) ?: return null
    val document = PsiDocumentManager.getInstance(file.project).getDocument(file) ?: return null
    if (document.textLength == 0) return arrayOf(file)

    var after = header.afterStart.coerceAtLeast(1)
    var before = header.beforeStart.coerceAtLeast(1)
    for (entry in body.subList(0, lineIndex)) {
      when (entry.tokenType) {
        PatchTokenTypes.CONTEXT_LINE -> {
          after++
          before++
        }
        PatchTokenTypes.ADDED_LINE -> after++
        PatchTokenTypes.REMOVED_LINE -> before++
      }
    }
    val patchText = sourceElement.containingFile.viewProvider.contents
    val content = if (line.range.isEmpty) "" else patchText.subSequence(line.range.startOffset + 1, line.range.endOffset)
    val targetOffset = hunkLineTargetOffset(document, listOf(after - 1, before - 1), content)
    return arrayOf(PatchHunkLineTarget(file, targetOffset))
  }

  /**
   * Returns the first file of the `+++ ` path above [headerLeaf], or of the `--- ` path when the `+++ ` path gives no file.
   * The `--- ` path is the target for `+++ /dev/null`, and for a rename that is not applied.
   */
  @RequiresReadLock
  private fun targetFileOf(headerLeaf: PsiElement): PsiFile? {
    val afterPathLine = PatchStructure.afterPathLineOf(headerLeaf) ?: return null
    afterPathLine.paths().firstOrNull()?.let { path -> firstFileOf(afterPathLine, path)?.let { return it } }
    val beforePathLine = PatchStructure.beforePathLineOf(headerLeaf) ?: return null
    return beforePathLine.paths().firstOrNull()?.let { firstFileOf(beforePathLine, it) }
  }
}

/**
 * The target of [PatchHunkLineNavigationHandler]: an offset in a project file. It navigates to [targetOffset] through
 * the default navigation of [com.intellij.psi.impl.PsiElementBase], which reads [getTextOffset].
 */
private class PatchHunkLineTarget(private val file: PsiFile, private val targetOffset: Int) : FakePsiElement() {
  override fun getParent(): PsiElement = file

  override fun getContainingFile(): PsiFile = file

  override fun getTextOffset(): Int = targetOffset

  override fun getTextRange(): TextRange = TextRange.from(targetOffset, 0)

  override fun getName(): String = file.name

  override fun isValid(): Boolean = file.isValid

  override fun equals(other: Any?): Boolean = other is PatchHunkLineTarget && other.file == file && other.targetOffset == targetOffset

  override fun hashCode(): Int = 31 * file.hashCode() + targetOffset
}
