// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.extensions

import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The filter of a product without technologies. Every extension applies to every project. */
internal class NoTechnologyFilter : TechnologyFilter {
  override fun supportsTechnologies(): Boolean = false

  override fun isEveryModuleApplicable(project: Project): Boolean = true

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean = true

  override fun getModificationCount(project: Project): Long = 0

  override suspend fun awaitLoaded(project: Project) {
  }

  override fun isLoaded(project: Project): Boolean = true

  override fun needsBackendFlow(project: Project): StateFlow<Boolean> = ALWAYS_TRUE

  override fun isApplicableFlow(module: PluginDescriptor, project: Project): StateFlow<Boolean> = ALWAYS_TRUE
}

private val ALWAYS_TRUE: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
