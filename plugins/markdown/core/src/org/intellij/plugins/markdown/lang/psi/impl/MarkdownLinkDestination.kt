// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.lang.psi.impl

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.model.Pointer
import com.intellij.model.psi.PsiExternalReferenceHost
import com.intellij.openapi.util.TextRange
import com.intellij.platform.backend.navigation.NavigationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.AbstractElementManipulator
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.util.IncorrectOperationException
import org.intellij.plugins.markdown.MarkdownIcons
import org.intellij.plugins.markdown.lang.psi.MarkdownElementVisitor
import org.intellij.plugins.markdown.lang.psi.MarkdownPsiElement
import org.intellij.plugins.markdown.lang.psi.MarkdownPsiElementFactory

class MarkdownLinkDestination(node: ASTNode): ASTWrapperPsiElement(node), PsiExternalReferenceHost, NavigationTarget, MarkdownPsiElement {
  companion object {
    @JvmStatic
    fun isPointEnclosedLink(text: String): Boolean = text.startsWith("<") && text.endsWith(">")
  }

  override fun accept(visitor: PsiElementVisitor) {
    when (visitor) {
      is MarkdownElementVisitor -> visitor.visitLinkDestination(this)
      else -> super.accept(visitor)
    }
  }

  override fun getReferences(): Array<PsiReference> {
    return ReferenceProvidersRegistry.getReferencesFromProviders(this)
  }

  internal class Manipulator: AbstractElementManipulator<MarkdownLinkDestination>() {
    @Throws(IncorrectOperationException::class)
    override fun handleContentChange(element: MarkdownLinkDestination, range: TextRange, newContent: String): MarkdownLinkDestination {
      val child = element.firstChild
      if (child is LeafPsiElement && child === element.lastChild) {
        child.replaceWithText(range.replace(child.text, newContent))
        return element
      }
      val text = range.replace(element.text, newContent)
      return element.replace(MarkdownPsiElementFactory.createLinkDestination(element.project, text)) as MarkdownLinkDestination
    }

    override fun getRangeInElement(element: MarkdownLinkDestination): TextRange {
      val text = element.text
      return when {
        isPointEnclosedLink(text) -> TextRange(1, text.length - 1)
        else -> TextRange.allOf(text)
      }
    }
  }

  override fun createPointer(): Pointer<out NavigationTarget> {
    return Pointer.hardPointer(this)
  }

  override fun computePresentation(): TargetPresentation {
    return TargetPresentation.builder(text)
      .icon(MarkdownIcons.EditorActions.Link)
      .presentation()
  }
}
