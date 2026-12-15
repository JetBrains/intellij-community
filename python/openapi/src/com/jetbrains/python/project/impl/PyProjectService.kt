// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.project.impl

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.jetbrains.python.project.PyProject
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus

// Implementation detail, do not use
@ApiStatus.Internal
@ApiStatus.NonExtendable
interface PyProjectService {
  suspend fun getPyProject(module: Module): PyProject?
  suspend fun getPyProjects(project: Project): List<PyProject>

  /** [getPyProjects] without the wait for the JPS model, see [com.jetbrains.python.project.pyProjects]. */
  fun getPyProjectsWithoutJpsSync(project: Project): List<PyProject>

  /** [getPyProject] without the wait for the JPS model, see [com.jetbrains.python.project.pyProject]. */
  fun getPyProjectWithoutJpsSync(module: Module): PyProject?

  /** See [com.jetbrains.python.project.asPyProjectCandidate]. */
  fun getPyProjectCandidate(module: Module): PyProject?

  /**
   * Whether [module] is a Python project in the current workspace model, by the rule of [getPyProject], without the
   * wait for the JPS model.
   */
  fun isPyProject(module: Module): Boolean

  /** See [com.jetbrains.python.project.dependencies]. */
  fun getDependencies(pyProject: PyProject): List<PyProject>

  /** See [com.jetbrains.python.project.pyProjectChanges]. */
  fun pyProjectChanges(project: Project): Flow<Unit>

  /** See [com.jetbrains.python.project.pyProjectGraphChanges]. */
  fun pyProjectGraphChanges(project: Project): Flow<Unit>
}
