// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaExperimentalApi::class, KaSpiExtensionPoint::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.KaSpiExtensionPoint
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionFile
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionNavigationTargetsProvider
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtElement

/**
 * A Resolve Extension file with a group of Compose resource accessors for one resource type.
 */
internal class ComposeResourcesResolveExtensionFile(
  private val packageName: String,
  private val content: ComposeResourcesResolveExtensionFileCacheService.ComposeResourcesResolveExtensionFileCacheEntry,
) : KaResolveExtensionFile() {

  override fun getFileName(): String = "light_" + content.fileName

  override fun getFilePackageName(): FqName = FqName(packageName)

  override fun getTopLevelClassifierNames(): Set<Name> = emptySet()

  override fun getTopLevelCallableNames(): Set<Name> = content.callableNames

  override fun buildFileText(): String = content.fileText

  override fun createNavigationTargetsProvider(): KaResolveExtensionNavigationTargetsProvider {
    return object : KaResolveExtensionNavigationTargetsProvider() {
      override fun KaSession.getNavigationTargets(element: KtElement): Collection<PsiElement> = listOf()
    }
  }

}