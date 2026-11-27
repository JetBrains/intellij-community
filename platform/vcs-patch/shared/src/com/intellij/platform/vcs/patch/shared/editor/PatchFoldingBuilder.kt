// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.lang.tree.util.children
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.isSingleLineBreak
import com.intellij.psi.PsiElement

/**
 * Folds each [PatchFileSection] and each [PatchHunk] of a patch.
 * A fold region covers the full element, with its first line: the `diff`, `Index: ` or `--- ` line of a section, and
 * the header line of a hunk. An element of one line gets no region.
 *
 * The builder also folds each run of two or more diffstat lines at the file level, by [isDiffstatLine].
 * A run ends at an empty line or at a line of another kind, so the summary line after the diffstat stays visible.
 *
 * The placeholder replaces the first line, so it tells what the element is:
 * - A section: the file path of its first path line with a path. A section without a path gets its first line.
 * - A hunk: its header line. A hunk without a header gets the plain placeholder.
 * - A diffstat run: the count of its files.
 *
 * The builder also puts a [PatchFoldSummary] on the node of each hunk.
 * [PatchFoldSummaryInlays] shows it after the placeholder, so the EDT does not walk the tree for the counts.
 * A tree without a pass of the builder gets the counts from [PatchFoldSummary.of].
 */
internal class PatchFoldingBuilder : FoldingBuilderEx(), DumbAware {
  override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
    val descriptors = ArrayList<FoldingDescriptor>()
    var diffstatStart: ASTNode? = null
    var diffstatEnd: ASTNode? = null
    var diffstatLines = 0
    for (child in root.node.getChildren(null)) {
      ProgressManager.checkCanceled()
      if (isSingleLineBreak(child)) continue
      if (isDiffstatPathLine(child)) {
        if (diffstatStart == null) diffstatStart = child
        diffstatEnd = child
        diffstatLines++
        continue
      }
      addDiffstatRegion(diffstatStart, diffstatEnd, diffstatLines, descriptors)
      diffstatStart = null
      diffstatEnd = null
      diffstatLines = 0
      when (child.elementType) {
        PatchTokenTypes.FILE_SECTION -> addSectionRegions(child, descriptors)
        PatchTokenTypes.HUNK -> addHunkRegion(child, descriptors)
      }
    }
    addDiffstatRegion(diffstatStart, diffstatEnd, diffstatLines, descriptors)
    return descriptors.toTypedArray()
  }

  private fun addSectionRegions(section: ASTNode, descriptors: MutableList<FoldingDescriptor>) {
    val sectionIndex = descriptors.size
    for (child in section.getChildren(null)) {
      ProgressManager.checkCanceled()
      if (child.elementType == PatchTokenTypes.HUNK) addHunkRegion(child, descriptors)
    }
    region(section, sectionName(section))?.let { descriptors.add(sectionIndex, it) }
  }

  private fun addHunkRegion(hunk: ASTNode, descriptors: MutableList<FoldingDescriptor>) {
    PatchFoldSummary.storeForHunk(hunk)
    val header = hunk.firstChildNode?.takeIf { it.elementType == PatchTokenTypes.HUNK_HEADER }
    region(hunk, header?.text ?: PLACEHOLDER)?.let(descriptors::add)
  }

  /**
   * Returns the last path of the first path line of [section] with a path: the new path of a `diff --git` line.
   * Returns the text of the first line when no path line of the header has a path.
   */
  private fun sectionName(section: ASTNode): String {
    return section.children()
             .takeWhile { it.elementType != PatchTokenTypes.HUNK }
             .filter { it.elementType == PatchTokenTypes.PATH_LINE }
             .firstNotNullOfOrNull { PatchPathLine.pathsOf(it.text).lastOrNull()?.path }
           ?: section.firstChildNode?.text.orEmpty()
  }

  /** Returns the region of the full [node], or null for an element of one line. */
  private fun region(node: ASTNode, placeholder: String): FoldingDescriptor? {
    val firstLine = node.firstChildNode ?: return null
    if (firstLine.textRange.endOffset == node.textRange.endOffset) return null
    return FoldingDescriptor(node, node.textRange, null, placeholder)
  }

  private fun addDiffstatRegion(first: ASTNode?, last: ASTNode?, lines: Int, descriptors: MutableList<FoldingDescriptor>) {
    if (first == null || last == null || lines < 2) return
    val placeholder = VcsBundle.message("patch.folding.diffstat.placeholder", lines)
    descriptors.add(FoldingDescriptor(first, TextRange(first.textRange.startOffset, last.textRange.endOffset), null, placeholder))
  }

  override fun getPlaceholderText(node: ASTNode): String = PLACEHOLDER

  override fun isCollapsedByDefault(node: ASTNode): Boolean = false
}

private const val PLACEHOLDER = "..."
