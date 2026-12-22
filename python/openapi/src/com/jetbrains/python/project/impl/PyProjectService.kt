// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.project.impl

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import com.jetbrains.python.project.PyProjectSettingsKey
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

  /** See [com.jetbrains.python.project.contentRoots] and the other roots of a [PyProject]. */
  fun getRootFiles(pyProject: PyProject): PyProjectRootFiles

  /** See [com.jetbrains.python.project.pyProject]. */
  fun findPyProject(element: PsiElement): PyProject?

  /** See [com.jetbrains.python.project.findPyProjectForFile]. */
  fun findPyProject(project: Project, file: VirtualFile): PyProject?

  /** See [com.jetbrains.python.project.pyProjectCandidate]. */
  fun findPyProjectCandidate(element: PsiElement): PyProject?

  /** See [com.jetbrains.python.project.findPyProjectCandidateForFile]. */
  fun findPyProjectCandidate(project: Project, file: VirtualFile): PyProject?

  /** See [com.jetbrains.python.project.pyProjectChanges]. */
  fun pyProjectChanges(project: Project): Flow<Unit>

  /** See [PyProject.isValid]. */
  fun isValid(pyProject: PyProject): Boolean

  /** See [com.jetbrains.python.project.pyProjectGraphChanges]. */
  fun pyProjectGraphChanges(project: Project): Flow<Unit>

  /**
   * A new copy of the state of [key] that [pyProject] stores, or `null` when it stores none. See
   * [com.jetbrains.python.project.PyProjectSettingsStore.read].
   */
  fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S?

  /** Stores [state] as the state of [key] for [pyProject]. See [com.jetbrains.python.project.PyProjectSettingsStore.write]. */
  fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S)
}
