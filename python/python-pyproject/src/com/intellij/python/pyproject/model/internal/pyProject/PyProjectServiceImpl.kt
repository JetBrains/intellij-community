package com.intellij.python.pyproject.model.internal.pyProject

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.psi.PsiElement
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.intellij.python.pyproject.model.internal.host.candidateOf
import com.intellij.python.pyproject.model.internal.host.pyProjectOf
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import com.jetbrains.python.project.PyProjectSettingsKey
import com.jetbrains.python.project.impl.PyProjectService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/**
 * The facade of the Python projects. Each call reads the current snapshot of the host, see
 * [com.intellij.python.pyproject.model.internal.host.PyProjectHost.currentSnapshot]. The snapshot maps the files and
 * the modules of the platform to the projects, and it gives their roots. The host gives their settings.
 */
internal class PyProjectServiceImpl : PyProjectService {
  override suspend fun getPyProject(module: Module): PyProject? {
    graphs(module.project).host.awaitLoaded()
    return getPyProjectWithoutJpsSync(module)
  }

  override suspend fun getPyProjects(project: Project): List<PyProject> {
    graphs(project).host.awaitLoaded()
    return getPyProjectsWithoutJpsSync(project)
  }

  override fun getPyProjectsWithoutJpsSync(project: Project): List<PyProject> =
    snapshot(project).pyProjects()

  override fun getPyProjectWithoutJpsSync(module: Module): PyProject? {
    if (module.isDisposed) return null
    return snapshot(module.project).pyProjectOf(module)
  }

  override fun getPyProjectCandidate(module: Module): PyProject? {
    if (module.isDisposed) return null
    return snapshot(module.project).candidateOf(module)
  }

  override fun isPyProject(module: Module): Boolean = getPyProjectWithoutJpsSync(module) != null

  override fun getDependencies(pyProject: PyProject): List<PyProject> {
    return snapshot(pyProject.project).dependenciesOf(pyProject)
  }

  override fun getRootFiles(pyProject: PyProject): PyProjectRootFiles = snapshot(pyProject.project).rootFilesOf(pyProject)

  override fun findPyProject(element: PsiElement): PyProject? {
    val snapshot = snapshot(element.project)
    return snapshot.pyProjectOf(snapshot.ownerOf(element))
  }

  override fun findPyProject(project: Project, file: VirtualFile): PyProject? {
    val snapshot = snapshot(project)
    return snapshot.pyProjectOf(snapshot.ownerOf(file))
  }

  override fun findPyProjectCandidate(element: PsiElement): PyProject? {
    val snapshot = snapshot(element.project)
    return snapshot.candidateOf(snapshot.ownerOf(element))
  }

  override fun findPyProjectCandidate(project: Project, file: VirtualFile): PyProject? {
    val snapshot = snapshot(project)
    return snapshot.candidateOf(snapshot.ownerOf(file))
  }

  override fun isValid(pyProject: PyProject): Boolean = snapshot(pyProject.project).isValid(pyProject)

  override fun pyProjectChanges(project: Project): Flow<Unit> = EvoPyProjectModel.getInstance(project).snapshotFlow().map { }

  override fun pyProjectGraphChanges(project: Project): Flow<Unit> = graphs(project).graph.filterNotNull().map { }

  override fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S? =
    graphs(pyProject.project).host.readSettings(pyProject, key)

  override fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S) {
    graphs(pyProject.project).host.writeSettings(pyProject, key, state)
  }

  private fun graphs(project: Project): PyProjectGraphService = PyProjectGraphService.getInstance(project)

  private fun snapshot(project: Project): HostSnapshot = graphs(project).host.currentSnapshot
}

/**
 * Waits until the workspace model of [this] project is synchronized with the JPS model. The global model, which holds
 * the SDK table, is synchronized first. Call it only in a non-modal context.
 */
internal suspend fun Project.awaitSynchronizationWithJpsModel() {
  @Suppress("UnsafeOpenServiceCast") // See IJPL-249625
  (WorkspaceModel.getInstance(this) as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()
}
