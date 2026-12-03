// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.vcs

import com.intellij.codeInsight.highlighting.PsiHighlightedReference
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.model.psi.ImplicitReferenceProvider
import com.intellij.model.psi.PsiSymbolReference
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.resolve.reference.UrlReferenceUtil
import com.intellij.psi.util.elementType
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes

internal class MarkdownIssueReferenceContributor : ImplicitReferenceProvider, Annotator, DumbAware {
  override fun getImplicitReference(element: PsiElement, offsetInElement: Int): PsiSymbolReference? {
    return getReferences(element).firstOrNull { offsetInElement < 0 || it.rangeInElement.containsOffset(offsetInElement) }
  }

  override fun annotate(element: PsiElement, holder: AnnotationHolder) {
    if (holder.isBatchMode) return
    for (reference in getReferences(element)) {
      if (reference !is PsiHighlightedReference) continue
      val message = reference.highlightMessage()
      val annotation = if (message == null) holder.newSilentAnnotation(reference.highlightSeverity())
      else holder.newAnnotation(reference.highlightSeverity(), message)
      reference.highlightReference(annotation.range(reference.absoluteRange)).create()
    }
  }

  private fun getReferences(element: PsiElement): Collection<PsiSymbolReference> {
    if (element.elementType != MarkdownTokenTypes.TEXT || !isApplicable(element)) return emptyList()
    return UrlReferenceUtil.getReferences(element)
  }
}

private tailrec fun isApplicable(element: PsiElement?): Boolean = when (element?.parent.elementType) {
  MarkdownElementTypes.EMPH,
  MarkdownElementTypes.STRONG,
  MarkdownElementTypes.STRIKETHROUGH,
  MarkdownElementTypes.HIGHLIGHT -> isApplicable(element?.parent)
  MarkdownElementTypes.PARAGRAPH,
  MarkdownElementTypes.TABLE_CELL,
  MarkdownTokenTypes.ATX_CONTENT,
  MarkdownTokenTypes.SETEXT_CONTENT -> true
  else -> false
}
