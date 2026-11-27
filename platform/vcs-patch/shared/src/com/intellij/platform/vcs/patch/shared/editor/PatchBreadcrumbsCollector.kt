// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.codeInsight.breadcrumbs.FileBreadcrumbsCollector
import com.intellij.lang.ASTNode
import com.intellij.lang.tree.util.children
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.vcs.patch.lang.PatchLanguage
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.ui.components.breadcrumbs.Crumb
import com.intellij.ui.components.breadcrumbs.StickyLineInfo
import com.intellij.xml.breadcrumbs.PsiFileBreadcrumbsCollector

/**
 * Gives the sticky lines of a patch file in O(log n) for each line.
 *
 * The sticky lines pass asks for the sticky lines at the end of each line. [PsiFileBreadcrumbsCollector] finds the
 * element at the offset with a walk over the children of each parent. A [PatchHunk] has a child for each line, so a
 * hunk of n lines costs O(n²) in each pass.
 * This collector reads the ranges of the [PatchFileSection] and [PatchHunk] elements from a list that is cached on the
 * file. The result is the same as the result of [PsiFileBreadcrumbsCollector] with [PatchBreadcrumbsProvider]: the hunk
 * and the section that contain the offset, the inner one first. A block contains each offset from its start to its end.
 * The end is included, because [PsiFileBreadcrumbsCollector] also reads the character before the offset.
 *
 * The crumbs and the change events come from [PsiFileBreadcrumbsCollector].
 */
internal class PatchBreadcrumbsCollector(private val project: Project) : FileBreadcrumbsCollector() {
  private val psiCollector = PsiFileBreadcrumbsCollector(project)

  override fun handlesFile(virtualFile: VirtualFile): Boolean =
    (virtualFile.fileType as? LanguageFileType)?.language == PatchLanguage && psiCollector.handlesFile(virtualFile)

  override fun watchForChanges(file: VirtualFile, editor: Editor, disposable: Disposable, changesHandler: Runnable) {
    psiCollector.watchForChanges(file, editor, disposable, changesHandler)
  }

  override fun computeCrumbs(virtualFile: VirtualFile, document: Document, offset: Int, forcedShown: Boolean?): Iterable<Crumb> =
    psiCollector.computeCrumbs(virtualFile, document, offset, forcedShown)

  override fun isShownInEditor(file: VirtualFile): Boolean = psiCollector.isShownInEditor(file)

  override fun computeStickyLineInfos(file: VirtualFile, document: Document, offset: Int): List<StickyLineInfo> {
    val psiFile = PsiManager.getInstance(project).findFile(file) as? PatchFile ?: return emptyList()
    val blocks = blocksOf(psiFile)
    val hunk = blocks.hunks.blockAt(offset)
    val section = blocks.sections.blockAt(offset)
    return listOfNotNull(hunk, section)
  }
}

/** The sticky lines of the [PatchHunk] and the [PatchFileSection] elements of a file, each list in the text order. */
private class PatchBlocks(val hunks: List<StickyLineInfo>, val sections: List<StickyLineInfo>)

private fun blocksOf(file: PsiFile): PatchBlocks = CachedValuesManager.getCachedValue(file) {
  val hunks = ArrayList<StickyLineInfo>()
  val sections = ArrayList<StickyLineInfo>()
  for (child in file.node.children()) {
    when (child.elementType) {
      PatchTokenTypes.FILE_SECTION -> {
        ProgressManager.checkCanceled()
        sections += infoOf(child)
        child.children().filter { it.elementType == PatchTokenTypes.HUNK }.mapTo(hunks, ::infoOf)
      }
      PatchTokenTypes.HUNK -> hunks += infoOf(child)
    }
  }
  CachedValueProvider.Result.create(PatchBlocks(hunks, sections), file)
}

private fun infoOf(block: ASTNode): StickyLineInfo = StickyLineInfo(block.psi)

/** Returns the block that contains [offset], with its end included, or null. The blocks do not overlap. */
private fun List<StickyLineInfo>.blockAt(offset: Int): StickyLineInfo? {
  var low = 0
  var high = size - 1
  while (low <= high) {
    val middle = (low + high) ushr 1
    val block = this[middle]
    when {
      offset < block.textOffset -> high = middle - 1
      offset > block.endOffset -> low = middle + 1
      else -> return block
    }
  }
  return null
}
