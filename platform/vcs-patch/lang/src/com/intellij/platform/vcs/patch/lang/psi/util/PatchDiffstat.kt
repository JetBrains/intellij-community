// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi.util

import com.intellij.lang.ASTNode
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.pathLines
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.util.siblings
import org.jetbrains.annotations.ApiStatus

/** The path, then the `|` and the count with the `+` and `-` characters, or `Bin` and the sizes of a binary file. */
internal val DIFFSTAT_LINE = Regex(""" (.*\S) +\| +(\d+( [+-]*)?|Bin( .*)?)""")

/**
 * Returns true when [line] is a line of a diffstat, as `git format-patch` writes it: ` path/a.txt | 2 +-`.
 * Only the form of the line decides. So a [PatchTokenTypes.TEXT] line of a commit message can be a diffstat line too.
 */
@ApiStatus.Internal
fun isDiffstatLine(line: CharSequence): Boolean = DIFFSTAT_LINE.matches(line)

/** Returns true when [node] is a [PatchTokenTypes.PATH_LINE] of a diffstat line. */
@ApiStatus.Internal
fun isDiffstatPathLine(node: ASTNode): Boolean =
  node.elementType == PatchTokenTypes.PATH_LINE && node.firstChildNode?.elementType == PatchTokenTypes.TEXT

/**
 * Returns true when [node] is one line break between two lines, as between the lines of a diffstat run.
 * The run rule of [PatchStructure.sectionOfDiffstatLine] and of `PatchFoldingBuilder` reads it.
 */
@ApiStatus.Internal
fun isSingleLineBreak(node: ASTNode): Boolean =
  node.elementType == TokenType.WHITE_SPACE && StringUtil.countNewLines(node.chars) == 1

/** Returns the [PatchFileSection] that the diffstat [line] counts, by the rules of [PatchStructure.sectionOfDiffstatLine]. */
internal fun diffstatSectionOf(line: PatchPathLine): PatchFileSection? {
  if (line.parent !is PsiFile || !isDiffstatPathLine(line.node)) return null
  val run = diffstatRunOf(line)
  val position = run.indexOf(line)
  val sections = run.last().siblings(withSelf = false)
    .takeWhile { !(it is PatchPathLine && isDiffstatPathLine(it.node)) }
    .filterIsInstance<PatchFileSection>()
    .onEach { ProgressManager.checkCanceled() }
    .toList()
  val path = line.paths().singleOrNull() ?: return sections.getOrNull(position)
  val matches = sections.filter { section -> section.pathLines().any { pathLine -> pathLine.paths().any { matches(it.path, path) } } }
  return when (matches.size) {
    0 -> null
    1 -> matches.single()
    else -> sections.getOrNull(position)?.takeIf { it in matches } ?: matches.first()
  }
}

/** Returns the diffstat lines of the run of [line], in the text order. One line break separates two lines of a run. */
private fun diffstatRunOf(line: PatchPathLine): List<PatchPathLine> {
  val before = line.siblings(forward = false, withSelf = false).diffstatLinesOfRun().toList().asReversed()
  val after = line.siblings(withSelf = false).diffstatLinesOfRun().toList()
  return before + line + after
}

private fun Sequence<PsiElement>.diffstatLinesOfRun(): Sequence<PatchPathLine> =
  takeWhile { isSingleLineBreak(it.node) || it is PatchPathLine && isDiffstatPathLine(it.node) }.filterIsInstance<PatchPathLine>()

private fun matches(sectionPath: String, path: PatchPathLine.PatchPath): Boolean =
  sectionPath == path.path || path.shortened && sectionPath.endsWith("/" + path.path)
