// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi.util

import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.pathLines
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.siblings
import org.jetbrains.annotations.ApiStatus

/**
 * The hunk structure of a Patch PSI tree: the hunk header of a hunk line, the hunk lines of a hunk, and the path lines
 * of a hunk.
 *
 * The consumers read the hunks only through these functions, so they do not depend on the shape of the tree.
 * Each hunk is a [PatchHunk]. A line break sequence between two hunk lines is in the hunk.
 * The path lines of a hunk are the [PatchPathLine] children of its [PatchFileSection] before the hunk.
 * The line breaks after the last hunk line are not.
 *
 * The object is public, because the shared module does not see an `internal` declaration of this module.
 */
@ApiStatus.Internal
object PatchStructure {
  /**
   * Returns the paths of the [PatchPathLine] elements in the [PatchFileSection] elements of [file], each path once, in
   * the text order. The paths of a diffstat are not in a section, so they are not in the result.
   * The result is cached on [file].
   */
  internal fun sectionPathsOf(file: PsiFile): Set<String> = CachedValuesManager.getCachedValue(file) {
    val paths = LinkedHashSet<String>()
    for (section in PsiTreeUtil.getChildrenOfTypeAsList(file, PatchFileSection::class.java)) {
      ProgressManager.checkCanceled()
      for (line in section.pathLines()) {
        line.paths().mapTo(paths) { it.path }
      }
    }
    CachedValueProvider.Result.create(paths, file)
  }

  /**
   * Returns the hunk header leaf of [line]: [line] itself when it is a [PatchTokenTypes.HUNK_HEADER], else the
   * [PatchHunk.header] of the hunk of [line]. Returns null when [line] is not in a hunk with a header.
   */
  internal fun hunkHeaderOf(line: PsiElement): PsiElement? {
    if (line.node.elementType == PatchTokenTypes.HUNK_HEADER) return line
    return (line.parent as? PatchHunk)?.header
  }

  /**
   * Returns the elements after the [header] leaf in its [PatchHunk], in the text order: the hunk lines and the line
   * break sequences between them. In a context hunk, the range lines are also in the sequence.
   */
  internal fun hunkLinesOf(header: PsiElement): Sequence<PsiElement> {
    if (header.parent !is PatchHunk) return emptySequence()
    return header.siblings(withSelf = false)
  }

  /**
   * Returns the paths of the hunk of the [header] leaf: the [PatchHunkPaths] after the path lines above the hunk
   * and after the header.
   * The function reads the path lines of the [PatchFileSection] of the hunk. For a hunk outside a section, it reads
   * the path lines at the file level after the last section before the hunk.
   * This is the rule of [com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker]: the paths start
   * empty at each open and each close of a section.
   */
  fun hunkPathsOf(header: PsiElement): PatchHunkPaths =
    hunkOf(header).siblings(forward = false, withSelf = false)
      .onEach { ProgressManager.checkCanceled() }
      .takeWhile { it !is PatchFileSection }
      .filterIsInstance<PatchPathLine>()
      .toList()
      .foldRight(PatchHunkPaths.NONE) { line, paths -> paths.afterLine(line.text) }
      .afterHunkHeader()

  /**
   * Returns the [PatchFileSection] with the changes that the diffstat [line] counts, or null when [line] is not a
   * diffstat line or no section matches.
   *
   * The diffstat of [line] is the run of diffstat lines around it at the file level, as `PatchFoldingBuilder` folds it.
   * Its sections are the sections after the run, up to the next diffstat line. Git writes the diffstat lines and the
   * sections in the same order.
   * - A section matches by path when one of its paths is the path of [line]. For a [PatchPathLine.PatchPath.shortened]
   *   path, a section path that ends with `/` and the path also matches.
   * - When one section matches, it is the result. When more sections match, the section at the position of [line] in
   *   the run is the result if it matches, else the first match. A path with no match gives null.
   * - A line without a path, as a rename `dir/{old => new}/file`, gives the section at its position in the run.
   */
  internal fun sectionOfDiffstatLine(line: PatchPathLine): PatchFileSection? = diffstatSectionOf(line)

  private fun hunkOf(header: PsiElement): PsiElement = header.parent as? PatchHunk ?: header
}
