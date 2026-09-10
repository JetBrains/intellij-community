// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaExperimentalApi::class)

package com.intellij.compose.ide.plugin.resources.resolveExtensions

import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider

private val Project.resolveExtensionProviderEP: ExtensionPointImpl<KaResolveExtensionProvider>
  get() = extensionArea.getExtensionPoint(KaResolveExtensionProvider.EP_NAME) as ExtensionPointImpl<KaResolveExtensionProvider>

private fun Project.registerResolveExtensionProvider() {
  resolveExtensionProviderEP.registerExtensions(listOf(ComposeResourcesResolveExtensionProvider()))
}

internal class ComposeResourcesResolveExtensionManager : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (isResolveExtensionFileGenerationEnabled) {
      project.registerResolveExtensionProvider()
    }
  }
}