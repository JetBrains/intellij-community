// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.backend.lang.references

import com.intellij.markdown.backend.lang.references.MarkdownProjectUtils.getMarkdownFilesScope
import com.intellij.markdown.backend.lang.references.MarkdownProjectUtils.hasMarkdownFiles
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.UseScopeEnlarger
import com.intellij.psi.util.PsiTreeUtil
import org.intellij.plugins.markdown.lang.MarkdownFileType
import org.intellij.plugins.markdown.lang.references.backtick.looksLikeSymbolName

internal class MarkdownReferenceUseScopeEnlarger : UseScopeEnlarger() {
  override fun getAdditionalUseScope(element: PsiElement): SearchScope? {
    if (element !is PsiNamedElement) return null
    if (element.useScope !is GlobalSearchScope) return null
    val project = element.project
    if (!hasMarkdownFiles(project)) return null

    val containerNames = getRequiredContainerNames(element)
    if (containerNames.isEmpty()) {
      return GlobalSearchScope.getScopeRestrictedByFileTypes(GlobalSearchScope.projectScope(project), MarkdownFileType.INSTANCE)
    }

    val markdownScope = getMarkdownFilesScope(project)
    val files = HashSet<VirtualFile>()
    val searchHelper = PsiSearchHelper.getInstance(project)
    for (name in containerNames) {
      searchHelper.processCandidateFilesForText(markdownScope, UsageSearchContext.IN_PLAIN_TEXT, true, name) { files.add(it); true }
    }
    return if (files.isEmpty()) null else GlobalSearchScope.filesWithoutLibrariesScope(project, files)
  }

  /**
   * Returns the names of the containers of [element]. A Markdown file must hold one of them to refer to [element].
   * The result is empty if the name of [element] is sufficient for a reference.
   * A name that starts with a capital letter can be the name of a nested class, and a code span can refer to a class by its short name.
   */
  private fun getRequiredContainerNames(element: PsiNamedElement): Set<String> {
    if (element is PsiFileSystemItem) return emptySet()
    val name = element.name
    if (name.isNullOrEmpty() || name.first().isUpperCase() || looksLikeSymbolName(name)) return emptySet()
    return generateSequence(PsiTreeUtil.getStubOrPsiParent(element)) { PsiTreeUtil.getStubOrPsiParent(it) }
      .takeWhile { it !is PsiFileSystemItem }
      .filterIsInstance<PsiNamedElement>()
      .mapNotNull { it.name }
      .filter { it.isNotBlank() }
      .toSet()
  }
}
