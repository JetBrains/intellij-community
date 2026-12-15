// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.platformBridge

import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.python.pyproject.model.internal.discovery.HostInput
import com.intellij.python.pyproject.model.internal.discovery.HostInputReader
import com.intellij.python.pyproject.model.internal.workspaceBridge.collectExcludedPaths
import com.intellij.python.pyproject.model.internal.workspaceBridge.collectSourceRootPaths

/** Reads the [HostInput] from the modules of the workspace model. */
internal class ModuleHostInputReader(private val project: Project) : HostInputReader {
  override suspend fun read(): HostInput {
    val storage = project.workspaceModel.currentSnapshot
    return HostInput(
      roots = getRootPaths(project, storage),
      excludedPaths = collectExcludedPaths(storage),
      sourceRootPaths = collectSourceRootPaths(storage),
    )
  }
}
