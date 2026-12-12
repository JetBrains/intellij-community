// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.psi.asUnderscoredIdentifier
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtensionFileCacheService
import com.intellij.compose.ide.plugin.resources.resolveExtensions.findKaSourceModule
import com.intellij.compose.ide.plugin.resources.resolveExtensions.isResolveExtensionFileGenerationEnabled
import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.parentOfType
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlTag
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.resolve.extensions.resolveExtensionScopeWithTopLevelDeclarations
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModuleOfTypeSafe
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtProperty


/**
 * Base class for Compose resources code insight features (e.g. find usages, rename)
 *
 * Handles the common case of differences between file-based resources and string value resources
 *
 * @see ComposeResourcesFileBase
 * @see ComposeResourcesXmlBase
 *
 */
internal interface ComposeResourcesBase {

  /** @return the file for file-based resources, strings.xml file for strings resources */
  fun getPsiFile(element: PsiElement): PsiFile?

  /** @return the name of the file for file-based resources, or the name of the property for string resources */
  fun getName(element: PsiElement): String?

  /** drawable, font dirs vs value dir */
  val validInnerComposeResourcesDirNames: Set<String>

  val fusActionType: ComposeResourcesUsageCollector.ActionType?
    get() = null

  val fusResourceBaseType: ComposeResourcesUsageCollector.ResourceBaseType?
    get() = null

  /**
   * Determines if the given element belongs to a Compose resources context.
   *
   * This function checks if the `element` is part of a Compose resources directory structure
   * by validating the parent directory's name and ensuring the file is located within a valid
   * Compose resources directory.
   *
   * @param element the PSI element to be examined
   * @return `true` if the element is part of a Compose resources directory, `false` otherwise
   */
  fun isComposeResourcesElement(element: PsiElement): Boolean {
    val psiFile = getPsiFile(element) ?: return false
    return psiFile.isComposeResourcesFile(validInnerComposeResourcesDirNames)
  }

  /**
   * Retrieves a top-level Kotlin property declaration from a Compose resource.
   *
   * This method attempts to fetch a Kotlin property (`KtProperty`) that matches
   * the name derived from the provided Compose resource element. The search is
   * scoped to the current project and looks for top-level property declarations.
   *
   * @param element the PSI element associated with the Compose resource
   * @return the top-level Kotlin property (`KtProperty`) if found, or `null` if no match is found
   */
  fun getKotlinPropertyFromComposeResource(element: PsiElement): KtProperty? {
    val name = getName(element) ?: return null
    val project = element.project
    val composeResourcePath = element.containingFile.virtualFile.toNioPathOrNull() ?: return null
    val composeData = ComposeResourcesDataProvider.findProviderForProject(project)
                        ?.getComposeDataForResourceFile(element.containingFile) ?: return null
    val tag = element.parentOfType<XmlTag>()?.name
    val type = ResourceType.stringEntries.firstOrNull { it.typeName == tag } ?: ResourceType.fromPath(composeResourcePath)
    val owner = composeData.sourceModule
    if (isResolveExtensionFileGenerationEnabled && owner != null) {
      val files = project.service<ComposeResourcesResolveExtensionFileCacheService>().getComposeResourcesDirectoryFiles(owner)
      if (files != null) {
        val identifier = Name.identifier(name)
        if (files.none { identifier in it.getTopLevelCallableNames() }) return null
        return owner.findKaSourceModule(project)?.findResourceProperty(composeData, identifier, type)
      }
    }

    val module = element.module ?: return null
    // Non-conventional compose resources dirs can be anywhere, so we search in the whole project
    val searchScope =
      if (composeData.isCustomDirectory) GlobalSearchScope.projectScope(project) else GlobalSearchScope.moduleScope(module)
    return KotlinPropertyShortNameIndex[name, project, searchScope]
      .filterIsInstance<KtProperty>() // even though it's called KotlinPropertyShortNameIndex it returns KtNamedDeclaration
      .filter { it.isTopLevel } // todo[alexandru.resiga] from 1.8.1 there will be only one declaration with that name
      .firstOrNull { it.typeReference?.getTypeText() == type.resourceName }
  }
}

@OptIn(KaExperimentalApi::class, KaAllowAnalysisOnEdt::class)
private fun KaSourceModule.findResourceProperty(data: ComposeResourcesData, name: Name, type: ResourceType): KtProperty? {
  val module = this
  return allowAnalysisOnEdt {
    analyze(module) {
      resolveExtensionScopeWithTopLevelDeclarations.callables(name)
        .mapNotNull { it.psi as? KtProperty }
        .firstOrNull {
          it.typeReference?.getTypeText() == type.resourceName &&
          it.receiverTypeReference?.text == "${data.nameOfResClass}.${type.accessorName}" &&
          it.containingKtFile.packageFqName.asString() == data.packageOfResClass &&
          it.getKaModuleOfTypeSafe<KaSourceModule>(module.project, useSiteModule = module) == module
        }
    }
  }
}

internal interface ComposeResourcesFileBase : ComposeResourcesBase {
  override fun getPsiFile(element: PsiElement): PsiFile? = element as? PsiFile
  override fun getName(element: PsiElement): String? = element.namedUnwrappedElement?.name?.withoutExtension?.asUnderscoredIdentifier()
  override val validInnerComposeResourcesDirNames: Set<String>
    get() = setOf("drawable", "font")
  override val fusResourceBaseType: ComposeResourcesUsageCollector.ResourceBaseType
    get() = ComposeResourcesUsageCollector.ResourceBaseType.FILE
}

internal interface ComposeResourcesXmlBase : ComposeResourcesBase {
  override fun getPsiFile(element: PsiElement): PsiFile? = element.containingFile?.takeIf { it.language == XMLLanguage.INSTANCE }
  override fun getName(element: PsiElement): String? =
    ((element as? XmlAttributeValue)?.value ?: element.text).asUnderscoredIdentifier()
  override val validInnerComposeResourcesDirNames: Set<String>
    get() = setOf("values")
  override val fusResourceBaseType: ComposeResourcesUsageCollector.ResourceBaseType
    get() = ComposeResourcesUsageCollector.ResourceBaseType.STRING
}
