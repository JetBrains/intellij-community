// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.lang.references.link

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.psi.ElementManipulators
import com.intellij.psi.NavigatablePsiElement
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.util.parentOfTypes
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownImage
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownLink
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownLinkDestination
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownLinkText
import org.intellij.plugins.markdown.lang.psi.util.LinkDefinitions
import org.intellij.plugins.markdown.ui.preview.accessor.openDirectoryInFileManager
import org.intellij.plugins.markdown.ui.preview.accessor.shouldOpenInFileManager

internal class MarkdownLinkTextGotoDeclarationHandler : GotoDeclarationHandler {
  override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor): Array<PsiElement>? {
    val linkPart = sourceElement?.parentOfTypes(MarkdownLinkText::class, MarkdownLinkDestination::class) ?: return null
    val link = linkPart.parent
    val destination = (linkPart as? MarkdownLinkDestination)
                      ?: (link as? MarkdownLink)?.linkDestination
                      ?: LinkDefinitions.findFor(link)?.linkDestination
                      ?: return null
    val valueRange = ElementManipulators.getValueTextRange(destination)
    if (valueRange.isEmpty) return null
    val fromLinkText = linkPart is MarkdownLinkText
    val referenceOffset = if (fromLinkText) valueRange.endOffset - 1 else offset - destination.textRange.startOffset
    val reference = destination.findReferenceAt(referenceOffset) ?: return null
    val targets = when (reference) {
      is PsiPolyVariantReference -> reference.multiResolve(false).mapNotNull { it.element }
      else -> listOfNotNull(reference.resolve())
    }
    val opensFolders = link.parent !is MarkdownImage && targets.any(::shouldOpenInFileManager)
    // The platform navigates from a destination that names no folder outside the project.
    if (!opensFolders) return if (fromLinkText) targets.toTypedArray() else null
    return targets.map { if (shouldOpenInFileManager(it)) FolderTarget(it as PsiDirectory) else it }.toTypedArray()
  }

  private fun shouldOpenInFileManager(element: PsiElement): Boolean {
    return element is PsiDirectory && shouldOpenInFileManager(element.project, element.virtualFile)
  }

  private class FolderTarget(private val directory: PsiDirectory) : FakePsiElement(), NavigatablePsiElement {
    override fun getName(): String = directory.name

    override fun getParent(): PsiElement = directory

    override fun canNavigate(): Boolean = directory.isValid

    override fun navigate(requestFocus: Boolean) {
      openDirectoryInFileManager(directory.virtualFile)
    }
  }
}
