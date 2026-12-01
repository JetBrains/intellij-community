// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.xml

import com.intellij.lang.html.HTMLLanguage
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.XmlElementFactory
import com.intellij.psi.html.HtmlTag
import com.intellij.psi.util.elementType
import com.intellij.psi.xml.XmlTag
import com.intellij.util.IncorrectOperationException
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewImageSpecProvider
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toLivePreviewImageSpec
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes

internal class HtmlLivePreviewImageSpecProvider : MarkdownLivePreviewImageSpecProvider {
  override fun getImageSpecs(element: PsiElement, editor: Editor): List<MarkdownLivePreviewSpec.Image> {
    if (element.elementType == MarkdownTokenTypes.HTML_TAG) {
      if (!element.text.startsWith("<img", ignoreCase = true)) return emptyList()
      return listOfNotNull(createImageTag(element)?.toImageSpec(element, editor))
    }
    val html = element.containingFile.viewProvider.getPsi(HTMLLanguage.INSTANCE) ?: return emptyList()
    val range = element.textRange
    return SyntaxTraverser.psiTraverser(html).onRange(range).filterIsInstance<HtmlTag>()
      .filter { it.name.equals("img", ignoreCase = true) && range.contains(it.textRange) }
      .mapNotNull { it.toImageSpec(it, editor) }
  }
}

private fun createImageTag(element: PsiElement): XmlTag? {
  try {
    val tag = XmlElementFactory.getInstance(element.project).createTagFromText(element.text, HTMLLanguage.INSTANCE)
    return tag.takeIf { it.name == "img" }
  }
  catch (_: IncorrectOperationException) {
    return null
  }
}

private fun XmlTag.toImageSpec(element: PsiElement, editor: Editor): MarkdownLivePreviewSpec.Image? {
  val source = getAttribute("src")?.displayValue ?: return null
  return element.toLivePreviewImageSpec(editor, source, getAttribute("alt")?.displayValue.orEmpty())
}
