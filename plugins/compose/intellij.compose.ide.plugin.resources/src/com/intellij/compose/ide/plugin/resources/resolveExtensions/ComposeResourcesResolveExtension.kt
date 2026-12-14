// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaSpiExtensionPoint::class, KaExperimentalApi::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.compose.ide.plugin.resources.ComposeResourcesData
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.GlobalSearchScopesCore
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSpiExtensionPoint
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtension
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionFile
import org.jetbrains.kotlin.name.FqName

internal class ComposeResourcesResolveExtension(
  private val data: ComposeResourcesData,
  private val module: Module,
) : KaResolveExtension() {

  private val owner = requireNotNull(data.sourceModule)

  private val generatedFiles: List<ComposeResourcesResolveExtensionFile>?
    get() = module.project.service<ComposeResourcesResolveExtensionFileCacheService>().getComposeResourcesDirectoryFiles(owner)

  override fun getKtFiles(): List<KaResolveExtensionFile> = generatedFiles.orEmpty()

  override fun getContainedPackages(): Set<FqName> = setOf(FqName(data.packageOfResClass))

  /**
   * Shadows the accessor roots of [module] after the first successful generation, even for an empty result.
   * The content scope of the module caches this scope, so
   * [ComposeResourcesResolveExtensionFileCacheService.updateComposeResourcesDirectoryFiles] invalidates the module state when the
   * condition changes.
   */
  override fun getShadowedScope(): GlobalSearchScope {
    if (generatedFiles == null) {
      return GlobalSearchScope.EMPTY_SCOPE
    }

    return GlobalSearchScopesCore.directoriesScope(module.project, true, *data.getAccessorRoots(module).toTypedArray())
  }
}
