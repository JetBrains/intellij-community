// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ClearableLazyValue
import com.intellij.openapi.util.KeyedExtensionCollector
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContextProvider
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import java.util.concurrent.ConcurrentHashMap

class PolyContextProviderExtensionCollector(private val epName: ExtensionPointName<PolyContextProviderExtensionPoint>)
  : KeyedExtensionCollector<PolyContextProvider, String>(epName) {

  private val allKinds = ClearableLazyValue.create {
    epName.extensions.asSequence()
      .mapNotNull { it.kind }
      .toSet()
  }

  private val entriesCache = ConcurrentHashMap<String, List<PolyContextProviderEntry>>()

  init {
    epName.addChangeListener(Runnable {
      allKinds.drop()
      entriesCache.clear()
    }, null)
  }

  fun allKinds(): Set<String> =
    allKinds.value

  /**
   * Gives the providers of [kind] in the order of their registration.
   */
  internal fun entriesOf(kind: String): List<PolyContextProviderEntry> =
    entriesCache.computeIfAbsent(kind) {
      epName.extensionList.asSequence()
        .filter { it.kind == kind }
        .map {
          @Suppress("DEPRECATION")
          val name = it.name?.takeIf { name -> name != PolyContextProviderExtensionPoint.ANY_NAME }
          PolyContextProviderEntry(name, it.instance)
        }
        .toList()
    }

  override fun keyToString(key: String): String = key

}

/**
 * A registered [provider]. A provider with a [registeredName] gives only this name, with the deprecated `isEnabled` methods.
 * A provider without it gives each name of the kind, with the `getContextName` methods.
 */
@Suppress("DEPRECATION")
internal class PolyContextProviderEntry(val registeredName: PolyContextName?, val provider: PolyContextProvider) {

  fun getPossibleContextNames(): Set<PolyContextName> =
    if (registeredName == null)
      provider.getPossibleContextNames()
    else
      setOf(registeredName)

  fun getContextName(file: PsiFile): PolyContextName? =
    if (registeredName == null)
      provider.getContextName(file)
    else
      registeredName.takeIf { provider.isEnabled(file) }

  fun getContextName(project: Project, file: VirtualFile): PolyContextName? =
    if (registeredName == null)
      provider.getContextName(project, file)
    else
      registeredName.takeIf { provider.isEnabled(file, project) }

  fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<PolyContextName, Int>> {
    if (registeredName == null) return provider.getContextNames(project, directory)
    val result = provider.isEnabled(project, directory)
    return CachedValueProvider.Result(result.value?.let { mapOf(registeredName to it) } ?: emptyMap(), *result.dependencyItems)
  }

  /**
   * Gives the names that [file] must not get. A provider with a [registeredName] forbids only this name,
   * and only for a [file] in the local file system.
   */
  fun getForbiddenNames(file: VirtualFile, isLocalFile: Boolean, project: Project): Set<PolyContextName> =
    when {
      registeredName == null -> provider.getForbiddenNames(file, project)
      isLocalFile && provider.isForbidden(file, project) -> setOf(registeredName)
      else -> emptySet()
    }
}
