// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.lang.references.paths

import com.intellij.openapi.paths.PathReference
import com.intellij.openapi.paths.PathReferenceProviderBase
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.OSAgnosticPathUtil
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownLinkDestination
import org.intellij.plugins.markdown.lang.references.ReferenceUtil

/**
 * Creates the file references of a Markdown link destination. They read and write the backslash escapes of CommonMark.
 * The extension point creates the instance for a link.
 * That instance runs first and replaces the file references of [com.intellij.openapi.paths.StaticPathReferenceProvider].
 *
 * With [isImage], the provider serves an image destination. Only the contributor of link destinations creates that instance.
 */
internal class MarkdownFileReferenceProvider(private val isImage: Boolean = false) : PathReferenceProviderBase() {
  override fun createReferences(
    psiElement: PsiElement, offset: Int, text: String, references: MutableList<in PsiReference>, soft: Boolean,
  ): Boolean {
    if (psiElement !is MarkdownLinkDestination) return false
    references.removeIf { it is FileReference }
    val referenceSet = object : FileReferenceSet(text, psiElement, offset, null, true, false, null) {
      override fun isUrlEncoded(): Boolean = true
      override fun isSoft(): Boolean = soft

      override fun isAbsolutePathReference(): Boolean {
        return OSAgnosticPathUtil.isAbsolute(pathString)
      }

      override fun computeDefaultContexts(): Collection<PsiFileSystemItem> {
        // Image paths fall back to the project root, as they do in the preview
        if (!isImage) return super.computeDefaultContexts()
        val contexts = super.computeDefaultContexts().toMutableList()
        val file = containingFile ?: return contexts
        val projectRoot = file.virtualFile?.let { BaseProjectDirectories.getInstance(file.project).getBaseDirectoryFor(it) }
        val directory = projectRoot?.let { file.manager.findDirectory(it) }
        if (directory != null) {
          contexts.add(directory)
        }
        if (isAbsolutePathReference()) {
          contexts.addAll(toFileSystemItems(*ManagingFS.getInstance().localRoots))
        }
        return contexts.distinct()
      }

      override fun createFileReference(range: TextRange, index: Int, text: String): FileReference {
        return MarkdownFileReference(this, range, index, text, isImage)
      }
    }
    references.addAll(referenceSet.allReferences)
    return false
  }

  override fun getPathReference(path: String, element: PsiElement): PathReference? = null
}

/**
 * The reference of an image resolves to the first valid result, so the directory of the document comes before the project root.
 */
private class MarkdownFileReference(referenceSet: FileReferenceSet, range: TextRange, index: Int, text: String, private val isImage: Boolean) :
  FileReference(referenceSet, range, index, text) {
  override fun decode(text: String): String = super.decode(ReferenceUtil.removeBackslashEscapes(text))

  override fun encode(name: String, psiElement: PsiElement): String? = super.encode(name, psiElement)?.let(ReferenceUtil::escapeParentheses)

  override fun rename(newName: String): PsiElement = super.rename(ReferenceUtil.escapeParentheses(newName))

  override fun handleElementRename(newElementName: String): PsiElement =
    super.handleElementRename(ReferenceUtil.escapeParentheses(newElementName))

  /** A name that holds a literal percent sign resolves when the decoded name finds no file. */
  override fun innerResolve(caseSensitive: Boolean, containingFile: PsiFile): Array<ResolveResult> {
    val results = super.innerResolve(caseSensitive, containingFile)
    if (results.isNotEmpty() || '%' !in text) return results
    val name = ReferenceUtil.removeBackslashEscapes(text)
    return contexts.asSequence()
      .filterIsInstance<PsiDirectory>()
      .mapNotNull { it.findFile(name) ?: it.findSubdirectory(name) }
      .map { PsiElementResolveResult(getOriginalFile(it)) }
      .toList()
      .toTypedArray()
  }

  override fun resolve(): PsiFileSystemItem? {
    if (!isImage) return super.resolve()
    return multiResolve(false).firstOrNull { it.isValidResult }?.element as? PsiFileSystemItem
  }

  override fun bindToElement(element: PsiElement, absolute: Boolean): PsiElement {
    val target = (element as? PsiFileSystemItem)?.virtualFile
    if (isImage && absolute && target != null) {
      return rename(encode(target.path, element) ?: target.path)
    }
    return super.bindToElement(element, absolute)
  }
}