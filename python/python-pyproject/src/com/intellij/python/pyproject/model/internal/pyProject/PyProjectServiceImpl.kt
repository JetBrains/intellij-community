package com.intellij.python.pyproject.model.internal.pyProject

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.modules
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.workspaceModel.ide.legacyBridge.findModule
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.impl.PyProjectService
import com.jetbrains.python.project.project
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class PyProjectServiceImpl : PyProjectService {
  override suspend fun getPyProject(module: Module): PyProject? = create(module, module.project.getSnapshot())
  override suspend fun getPyProjects(project: Project): List<PyProject> {
    val storage = project.getSnapshot()
    return project.modules.mapNotNull { create(it, storage) }
  }

  override fun getPyProjectsWithoutJpsSync(project: Project): List<PyProject> = project.getPyProjectsWithCurrentStorage().first

  override fun getPyProjectWithoutJpsSync(module: Module): PyProject? =
    create(module, WorkspaceModel.getInstance(module.project).currentSnapshot)

  override fun isPyProject(module: Module): Boolean = getPyProjectWithoutJpsSync(module) != null

  override fun getPyProjectCandidate(module: Module): PyProject? =
    createCandidate(module, WorkspaceModel.getInstance(module.project).currentSnapshot)

  override fun getDependencies(pyProject: PyProject): List<PyProject> {
    val project = pyProject.project
    @Suppress("DEPRECATION") val module = pyProject.residesOnModule.takeUnless { it.isDisposed } ?: return emptyList()
    val storage = WorkspaceModel.getInstance(project).currentSnapshot
    val entity = module.findModuleEntity(storage) ?: return emptyList()
    // The model records the dependencies of a `pyproject.toml` in its entity and writes no module dependency. A project
    // without that record keeps the project links of the user, and these are module dependencies. Code insight reads
    // this on each walk of the roots, so each name is resolved alone and not through all projects.
    val declared = entity.pyProjectTomlEntity?.dependencies
                   ?: entity.dependencies.filterIsInstance<ModuleDependency>().map { it.module.name }
    val names = declared.distinct() - entity.name
    return names.mapNotNull { name -> storage.resolve(ModuleId(name))?.findModule(storage)?.let { create(it, storage) } }
  }

  override fun pyProjectChanges(project: Project): Flow<Unit> = EvoPyProjectModel.getInstance(project).snapshotFlow().map { }
}

/** Every `PyProject` of [this] project, and the storage they were read from. Read more data from the same storage. */
internal suspend fun Project.getPyProjectsWithStorage(): Pair<List<PyProject>, ImmutableEntityStorage> {
  val storage = getSnapshot()
  return modules.mapNotNull { create(it, storage) } to storage
}

/**
 * [getPyProjectsWithStorage] without the wait for the synchronization with the JPS model. While the project opens, the
 * storage can be the workspace model cache of the last session. For a reader that recomputes on each change of the
 * workspace model, such as `EvoPyProjectModel`: the synchronization is such a change.
 */
internal fun Project.getPyProjectsWithCurrentStorage(): Pair<List<PyProject>, ImmutableEntityStorage> {
  val storage = WorkspaceModel.getInstance(this).currentSnapshot
  return modules.mapNotNull { create(it, storage) } to storage
}

private suspend fun Project.getSnapshot(): ImmutableEntityStorage {
  awaitSynchronizationWithJpsModel()
  return WorkspaceModel.getInstance(this).currentSnapshot
}

/**
 * Waits until the workspace model of [this] project is synchronized with the JPS model. The global model, which holds
 * the SDK table, is synchronized first. Call it only in a non-modal context.
 */
internal suspend fun Project.awaitSynchronizationWithJpsModel() {
  @Suppress("UnsafeOpenServiceCast") // See IJPL-249625
  (WorkspaceModel.getInstance(this) as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()
}
