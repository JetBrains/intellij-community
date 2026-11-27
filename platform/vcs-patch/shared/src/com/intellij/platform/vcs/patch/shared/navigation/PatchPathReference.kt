// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.openapi.util.TextRange
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference

/**
 * A soft reference from a segment of a path of a [PatchPathLine] to the project files and directories at that segment.
 * [PatchPathReferenceSet] holds the rules of the candidates.
 *
 * The reference does not rename and does not bind: a patch is a record of a change, so a rename of the file does not
 * change the patch text. The reference is soft, so a missing file is no error.
 *
 * The reference gives no completion variants. `PatchPathCompletionContributor` in `intellij.platform.vcs.patch.backend`
 * completes the path.
 */
internal class PatchPathReference(set: PatchPathReferenceSet, range: TextRange, index: Int, text: String)
  : FileReference(set, range, index, text) {

  private val patchPathSet: PatchPathReferenceSet get() = fileReferenceSet as PatchPathReferenceSet

  /** Returns the chain candidates, then the suffix candidates. Only the chain candidates go through `ResolveCache`. */
  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    val chain = chainCandidates()
    val suffix = patchPathSet.suffixCandidates(index)
    if (suffix.isEmpty()) return chain
    val result = LinkedHashSet<ResolveResult>()
    result += chain
    val psiManager = PsiManager.getInstance(element.project)
    suffix.mapNotNullTo(result) { file ->
      val target = if (file.isDirectory) psiManager.findDirectory(file) else psiManager.findFile(file)
      target?.let { PsiElementResolveResult(it) }
    }
    return result.toTypedArray()
  }

  /** Returns the contexts of the chain resolve: the chain candidates of the segment before, without its suffix candidates. */
  override fun getContexts(): Collection<PsiFileSystemItem> {
    val previous = if (index > 0) fileReferenceSet.getReference(index - 1) as? PatchPathReference else null
    if (previous == null) return super.getContexts()
    return previous.chainCandidates().mapNotNull { it.element as? PsiFileSystemItem }
  }

  /** Resolves an empty segment, as in `a//b`, to its context. */
  override fun innerResolveInContext(text: String, context: PsiFileSystemItem, result: MutableCollection<in ResolveResult>,
                                     caseSensitive: Boolean) {
    if (text.isEmpty() && !isLast) {
      result += PsiElementResolveResult(context)
      return
    }
    super.innerResolveInContext(text, context, result, caseSensitive)
  }

  override fun getVariants(): Array<Any> = emptyArray()

  /** Returns the element without a change: a patch is a record of a change, and the reference is soft. */
  override fun handleElementRename(newElementName: String): PsiElement = element

  /** Returns the element without a change: a patch is a record of a change, and the reference is soft. */
  override fun bindToElement(element: PsiElement, absolute: Boolean): PsiElement = this.element

  /** Returns the element without a change: a patch is a record of a change, and the reference is soft. */
  override fun bindToElement(element: PsiElement): PsiElement = this.element

  private fun chainCandidates(): Array<ResolveResult> = super.multiResolve(false)
}
