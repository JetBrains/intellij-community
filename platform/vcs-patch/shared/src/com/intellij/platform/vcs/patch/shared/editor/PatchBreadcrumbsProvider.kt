// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.lang.Language
import com.intellij.platform.vcs.patch.lang.PatchLanguage
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.PsiElement
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider
import com.intellij.util.PathUtil

/**
 * Gives the sticky lines of a patch file: the first line of each [PatchFileSection] and of each [PatchHunk].
 * Thus the editor keeps the `diff` line of a file and the `@@` line of a hunk at the top while the hunk scrolls.
 *
 * The sticky lines come from the breadcrumbs providers. The breadcrumbs bar of a patch file is hidden by default,
 * because the sticky lines show the same elements. A user can show the bar in the breadcrumbs settings.
 *
 * The crumb of a section is the file name of its `+++` path. A section without one takes its `---` path, then the
 * first path of its other path lines. The crumb of a hunk is its first line that is not the `***************` line
 * of a context hunk.
 */
internal class PatchBreadcrumbsProvider : BreadcrumbsProvider {
  override fun getLanguages(): Array<Language> = arrayOf(PatchLanguage)

  override fun acceptElement(element: PsiElement): Boolean = element is PatchFileSection || element is PatchHunk

  override fun getElementInfo(element: PsiElement): String = when (element) {
    is PatchFileSection -> sectionPath(element)?.let { PathUtil.getFileName(it) } ?: firstLine(element)
    else -> firstLine(element)
  }

  override fun getElementTooltip(element: PsiElement): String? = if (element is PatchFileSection) sectionPath(element) else null

  override fun isShownByDefault(): Boolean = false

  private fun sectionPath(section: PatchFileSection): String? {
    val lines = section.children.filterIsInstance<PatchPathLine>()
    fun headerPath(prefix: String): String? = lines.firstOrNull { it.text.startsWith(prefix) }?.paths()?.firstOrNull()?.path
    return headerPath("+++ ") ?: headerPath("--- ") ?: lines.firstNotNullOfOrNull { it.paths().firstOrNull()?.path }
  }

  private fun firstLine(element: PsiElement): String =
    element.text.lineSequence().firstOrNull { line -> line.isNotBlank() && !line.all { it == '*' } }?.trim().orEmpty()
}
