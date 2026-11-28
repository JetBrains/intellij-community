// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.requirementsTxt

import com.intellij.openapi.components.service
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus

/** Writes the packages that the code of a [PyProject] imports into its requirements file. */
@ApiStatus.Internal
interface PyRequirementsSyncService {
  /** Adds the imported packages of [pyProject] to its requirements file, and notifies the user of the result. */
  suspend fun syncWithImports(pyProject: PyProject)

  companion object {
    fun getInstance(): PyRequirementsSyncService = service()
  }
}