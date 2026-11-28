// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.impl

import com.intellij.openapi.module.Module
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.pyproject.model.internal.SuggestedSdk
import com.intellij.python.pyproject.model.internal.suggestSdk
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import org.jetbrains.annotations.ApiStatus


/**
 * The project whose directory holds the environment of [toolId] for this one: the root of the workspace it takes part
 * in, or this project itself when it takes part in none.
 *
 * `null` when the workspace root is no Python project. Its directory is then unknown, and this project's own
 * directory is the wrong one: a member holds neither the environment nor the lock file of its workspace (PY-92193).
 */
@ApiStatus.Internal
suspend fun PyProject.getSdkAssociatedPyProject(toolId: ToolId): PyProject? {
  val rootModule = getToolRootModule(toolId) ?: return this
  return rootModule.asPyProject()
}

/**
 * The root of the workspace of [toolId] that this project takes part in. `null` when it takes part in none, or when
 * the root is no Python project.
 */
@ApiStatus.Internal
suspend fun PyProject.getToolRootPyProject(toolId: ToolId): PyProject? = getToolRootModule(toolId)?.asPyProject()

@Suppress("DEPRECATION") // The SDK suggestion reads the module.
private suspend fun PyProject.getToolRootModule(toolId: ToolId): Module? =
  when (val r = residesOnModule.suggestSdk()) {
    // Workspace suggested by uv
    is SuggestedSdk.SameAs -> if (r.accordingTo == toolId) r.parentModule else null
    null, is SuggestedSdk.PyProjectIndependent -> null
  }
