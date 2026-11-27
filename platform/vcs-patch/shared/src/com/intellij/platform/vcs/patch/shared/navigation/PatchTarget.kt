// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.openapi.diff.impl.patch.PatchFormatConstants
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.lang.PatchLanguage
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine.PatchPath
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * Returns the first file of [path] in [line] by the rules of [PatchPathReferenceSet], or null when the path does not resolve.
 */
@RequiresReadLock
internal fun firstFileOf(line: PatchPathLine, path: PatchPath): PsiFile? {
  val lastReference = PatchPathReferenceSet(line, path).lastReference ?: return null
  return lastReference.multiResolve(false).firstNotNullOfOrNull { it.element as? PsiFile }
}

/** Finds the project file and the line that a hunk line of a patch points to. */
@ApiStatus.Internal
object PatchTargets {
  /**
   * Returns the first project file of [path] by the rules of [PatchPathReferenceSet], or null when the path does not resolve.
   * [path] is a path of a `FilePatch`: it has no `a/` or `b/` prefix.
   *
   * The function resolves the path in a `+++ ` line of a light Patch file. Thus the patch diff viewers, which show no
   * header lines, use the same rules as the references of a patch file.
   */
  @RequiresReadLock
  fun findPatchTargetFile(project: Project, path: String): PsiFile? {
    val text = "+++ \"${PatchFormatConstants.B_PREFIX}${escapedPath(path.replace('\\', '/'))}\""
    val patchFile = PsiFileFactory.getInstance(project).createFileFromText("target.patch", PatchLanguage, text)
    val line = PsiTreeUtil.findChildOfType(patchFile, PatchPathLine::class.java) ?: return null
    val patchPath = line.paths().singleOrNull() ?: return null
    return firstFileOf(line, patchPath)
  }

  /**
   * Returns the target offset of a hunk line in [document].
   *
   * [lines] are the 0-based candidate lines, the preferred line first. The first line whose text equals [content] wins,
   * else the first line. The line is clamped to the document. The offset is at the first non-blank character of the
   * line, or at the line start for a blank line. An empty [lines] or an empty document gives 0.
   */
  fun hunkLineTargetOffset(document: Document, lines: List<Int>, content: CharSequence): Int {
    if (lines.isEmpty() || document.textLength == 0) return 0
    val text = document.immutableCharSequence
    val lineCount = document.lineCount
    fun textOf(line: Int): CharSequence? {
      if (line !in 0 until lineCount) return null
      return text.subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line))
    }

    val line = (lines.firstOrNull { textOf(it)?.contentEquals(content) == true } ?: lines.first()).coerceIn(0, lineCount - 1)
    val lineStart = document.getLineStartOffset(line)
    val lineEnd = document.getLineEndOffset(line)
    var offset = lineStart
    while (offset < lineEnd && text[offset].isWhitespace()) offset++
    return if (offset == lineEnd) lineStart else offset
  }
}

/**
 * Returns [path] in the C-style quoted form of Git, without the quotes. The quoted path of a [PatchPathLine] decodes
 * these escapes, so a quote or a tab of [path] stays as it is.
 * The caller replaces each backslash with a `/` first: [PatchPathReferenceSet] splits a path without escapes also at a
 * backslash, but a path with escapes only at a `/`.
 */
private fun escapedPath(path: String): String = buildString {
  for (char in path) {
    when (char) {
      '\\' -> append("\\\\")
      '"' -> append("\\\"")
      '\t' -> append("\\t")
      '\n' -> append("\\n")
      '\r' -> append("\\r")
      else -> append(char)
    }
  }
}
