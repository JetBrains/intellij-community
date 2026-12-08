// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.model.psi.headers.html

import com.intellij.codeInsight.daemon.EmptyResolveMessageProvider
import com.intellij.openapi.paths.PathReference
import com.intellij.openapi.paths.PathReferenceProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlFile
import com.intellij.util.io.URLUtil
import com.intellij.xml.util.AnchorReference
import com.intellij.xml.util.HtmlAnchorResolver
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownFile
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownHeader
import org.intellij.plugins.markdown.lang.references.ReferenceUtil
import org.intellij.plugins.markdown.model.psi.headers.HeaderAnchorLinkDestinationReference

/**
 * Lets the anchor of an HTML link in a Markdown file, e.g., `<a href="file.md#header">`, resolve to a target in a Markdown file.
 * It wraps the anchor reference of the platform: a second reference of the same range merges with it into a reference
 * that `HtmlUnknownAnchorTargetInspection` does not check.
 */
internal class MarkdownHtmlAnchorReferenceProvider : PathReferenceProvider {
  override fun createReferences(psiElement: PsiElement, references: MutableList<PsiReference>, soft: Boolean): Boolean {
    // The anchor of another attribute has its own target, e.g., `usemap="#map"` an image map.
    if ((psiElement as? XmlAttributeValue)?.parent?.let { it is XmlAttribute && it.localName.equals("href", true) } != true) return false
    val index = references.indexOfFirst { it is AnchorReference }
    val reference = references.getOrNull(index)
    if (reference !is EmptyResolveMessageProvider) return false
    val targetFile = when {
      psiElement.value.startsWith('#') -> findHostMarkdownFile(psiElement)
      else -> ReferenceUtil.findFileReference(references)?.resolve() as? MarkdownFile
    }
    references[index] = MarkdownHtmlAnchorReference(reference, targetFile ?: return false)
    return false
  }

  override fun getPathReference(path: String, element: PsiElement): PathReference? = null

  private class MarkdownHtmlAnchorReference<T>(private val reference: T, private val targetFile: PsiFile)
    : PsiReference by reference, EmptyResolveMessageProvider by reference, AnchorReference
    where T : PsiReference, T : EmptyResolveMessageProvider {

    /** An HTML anchor wins over a header with the same anchor, so there is one target. */
    override fun resolve(): PsiElement? {
      val anchor = URLUtil.unescapePercentSequences(canonicalText)
      return reference.resolve() ?: findHtmlAnchor(anchor) ?: MarkdownHeader.findByAnchor(targetFile, anchor.lowercase()).firstOrNull()
    }

    private fun findHtmlAnchor(anchor: String): PsiElement? {
      val htmlFile = findInjectedHtmlFile(targetFile) as? XmlFile
      val value = htmlFile?.let { HtmlAnchorResolver.findAnchor(it, anchor) }
      return value ?: HeaderAnchorLinkDestinationReference.getCachedInlineAnchors(targetFile)[anchor]?.firstOrNull()
        ?.let { targetFile.findElementAt(it.range.startOffset) }
    }

    override fun isReferenceTo(element: PsiElement): Boolean = element.manager.areElementsEquivalent(resolve(), element)

    // Kotlin does not delegate a default method of a Java interface.
    override fun getVariants(): Array<Any> = reference.variants
  }
}
