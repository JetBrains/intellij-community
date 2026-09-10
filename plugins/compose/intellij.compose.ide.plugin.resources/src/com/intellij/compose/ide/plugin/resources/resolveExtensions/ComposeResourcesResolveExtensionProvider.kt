// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaExperimentalApi::class, KaSpiExtensionPoint::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.openapi.components.service
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSpiExtensionPoint
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtension
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider

internal class ComposeResourcesResolveExtensionProvider : KaResolveExtensionProvider() {

  override fun provideExtensionsFor(module: KaModule): List<KaResolveExtension> {
    if (!isResolveExtensionFileGenerationEnabled) return emptyList()
    if (module !is KaSourceModule) return emptyList()

    return module.project
      .service<ComposeResourcesResolveExtensionFileCacheService>()
      .getOrCreateModuleExtensions(module)
  }

}

