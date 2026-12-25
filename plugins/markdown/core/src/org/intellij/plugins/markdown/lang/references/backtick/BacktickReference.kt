// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.lang.references.backtick

import com.intellij.find.findUsages.TextOccurrenceReference
import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.NavigationItem
import com.intellij.navigation.PsiElementNavigationItem
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.ResolveResult
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.psi.impl.source.resolve.ResolveCache
import com.intellij.util.indexing.FindSymbolParameters
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeSpan
import org.jetbrains.annotations.ApiStatus

class BacktickReference(element: MarkdownCodeSpan, range: TextRange) :
  PsiPolyVariantReferenceBase<MarkdownCodeSpan>(element, range, true), TextOccurrenceReference {

  private object Resolver : ResolveCache.PolyVariantResolver<BacktickReference> {
    override fun resolve(ref: BacktickReference, incompleteCode: Boolean): Array<ResolveResult> {
      return ref.tryResolve()
    }
  }

  override fun isReferenceTo(element: PsiElement): Boolean {
    val name = canonicalText
    if (!looksLikeSymbolName(name) || !shouldSearchInClasses(name)) {
      return super.isReferenceTo(element)
    }

    // Avoid invoking expensive `multiResolve` for all classes / symbols
    if (element is NavigationItem) return element.name == name
    if (element is PsiNamedElement) return element.name == name
    return false
  }

  override fun bindToElement(element: PsiElement): PsiElement {
    if (isReferenceTo(element)) return getElement()
    return super.bindToElement(element)
  }

  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    val file = element.containingFile
    return ResolveCache.getInstance(file.project).resolveWithCaching(this, Resolver, true, incompleteCode, file)
  }

  override fun handleElementRename(newElementName: String): PsiElement {
    val contentRange = element.getContentRange() ?: return element
    if (rangeInElement == contentRange) return super.handleElementRename(newElementName)

    val content = contentRange.substring(element.text)
    val relativeRange = rangeInElement.shiftLeft(contentRange.startOffset)
    return ElementManipulators.handleContentChange(
      element,
      content.replaceRange(relativeRange.startOffset, relativeRange.endOffset, newElementName),
    )
  }

  private fun tryResolve(): Array<ResolveResult> {
    val name = canonicalText
    val navigationItems = mutableListOf<NavigationItem>()

    if (isFile()) {
      resolveWithContributor(name, name, element.project, ChooseByNameContributorEx.FILE_EP_NAME, navigationItems)
    } else {
      if (shouldSearchInClasses(name)) {
        resolveWithContributor(name, name, element.project, ChooseByNameContributorEx.CLASS_EP_NAME, navigationItems)
      }
      if (looksLikeSymbolName(name)) {
        resolveWithContributor(name, name, element.project, ChooseByNameContributorEx.SYMBOL_EP_NAME, navigationItems)
      }
    }

    return navigationItems
      .asSequence()
      .mapNotNull { item -> item.toPsiElement() }
      .filter { it.isValid }
      .distinct()
      .map { PsiElementResolveResult(it) }
      .toList()
      .toTypedArray()
  }

  private fun resolveWithContributor(
    name: String,
    pattern: String,
    project: Project,
    contributors: ExtensionPointName<ChooseByNameContributor>,
    items: MutableList<NavigationItem>
  ) {
    if (items.size > MAX_RESOLVED_ITEMS) return
    for (contributor in DumbService.getInstance(project).filterByDumbAwareness(contributors.extensionList)) {
      if (contributor is ChooseByNameContributorEx) {
        contributor.processElementsWithName(
          name,
          { item ->
            items.add(item)
            items.size <= MAX_RESOLVED_ITEMS
          },
          FindSymbolParameters.wrap(pattern, project, false)
        )
      }
      else {
        items.addAll(contributor.getItemsByName(name, pattern, project, false))
      }
      if (items.size > MAX_RESOLVED_ITEMS) break
    }
  }

  private fun shouldSearchInClasses(elementName: String): Boolean = elementName.length > 2

  private fun isFile(): Boolean {
    val filetype = FileTypeRegistry.getInstance().getFileTypeByFileName(canonicalText)
    val endOffset = rangeInElement.endOffset - filetype.defaultExtension.length - 1
    return filetype != UnknownFileType.INSTANCE && rangeInElement.startOffset < endOffset
  }

  private fun NavigationItem.toPsiElement(): PsiElement? {
    return when (this) {
      is PsiElement -> this
      is PsiElementNavigationItem -> targetElement
      else -> null
    }
  }

  private companion object {
    private const val MAX_RESOLVED_ITEMS = 5
  }
}

/** Returns `true` if a code span that holds only [name] can refer to a symbol. A shorter name needs the `Class#member` form. */
@ApiStatus.Internal
fun looksLikeSymbolName(name: String): Boolean =
  name.length >= Registry.intValue("markdown.backtick.reference.symbol.length") && NameUtil.nameToWordList(name).size > 1
