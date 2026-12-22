// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.module

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.CustomImlComponentService
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.TechnologyFilterListener
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ProjectSettingsEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibrarySync
import com.intellij.python.pyproject.model.evolution.writeInterpreterToModule
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.discovery.HostInput
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pyproject.model.internal.platformBridge.getRootPaths
import com.intellij.python.pyproject.model.internal.pyProject.awaitSynchronizationWithJpsModel
import com.intellij.python.pyproject.model.internal.pyProject.baseDirOf
import com.intellij.python.pyproject.model.internal.workspaceBridge.affectsWorkspaceLayout
import com.intellij.python.pyproject.model.internal.workspaceBridge.cleanupPyProjectBasedModulesImpl
import com.intellij.python.pyproject.model.internal.workspaceBridge.collectExcludedPaths
import com.intellij.python.pyproject.model.internal.workspaceBridge.collectSourceRootPaths
import com.intellij.python.pyproject.model.internal.workspaceBridge.rebuildProjectModel
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectSettingsKey
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Keeps each Python project in a module of the workspace model. A write gives each discovered project a module with its `PyProjectTomlWorkspaceEntity`. The snapshot is a view of the current storage of the
 * workspace model, see [ModuleHostSnapshot]. The roots of a project are the roots of its module.
 *
 * The version is the version of the workspace model storage. A write reads it after the write, so a later write of
 * another writer can be in it too. A reader that waits for this version therefore never waits too short.
 */
internal class ModuleHost(private val project: Project) : PyProjectHost {
  /**
   * A view of the current storage of the workspace model. The cast is the sanctioned way to reach this API. The pointer
   * holds the version and the storage of one state, so the snapshot is the state at that version.
   */
  override val currentSnapshot: HostSnapshot
    get() {
      val pointer = (project.workspaceModel as WorkspaceModelInternal).entityStorage.pointer
      return ModuleHostSnapshot(project, pointer.storage, HostVersion(pointer.version))
    }

  override val changes: Flow<Unit>
    get() = merge(
      project.workspaceModel.eventLog.filter { it.affectsPyProjects() }.map { },
      technologyChanges(),
    )

  override suspend fun write(projects: List<DiscoveredPyProject>): HostVersion {
    rebuildProjectModel(project, projects)
    return currentSnapshot.version
  }

  override suspend fun cleanup(): HostVersion {
    cleanupPyProjectBasedModulesImpl(project)
    return currentSnapshot.version
  }

  override suspend fun awaitLoaded() {
    project.awaitSynchronizationWithJpsModel()
  }

  override suspend fun readInput(): HostInput {
    val storage = project.workspaceModel.currentSnapshot
    return HostInput(
      roots = getRootPaths(project, storage),
      excludedPaths = collectExcludedPaths(storage),
      sourceRootPaths = collectSourceRootPaths(storage),
    )
  }

  /** The module keeps the state in its `.iml` file. */
  override fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S? =
    CustomImlComponentService.getInstance(project).getComponentValue(moduleOf(pyProject), key.id, key.stateClass)

  override fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S) {
    val module = moduleOf(pyProject)
    WriteAction.run<Throwable> {
      CustomImlComponentService.getInstance(project).setComponentValueBlocking(module, key.id, state)
    }
  }

  override suspend fun writeInterpreter(pyProject: PyProject, interpreter: PythonInterpreter?): PyResult<Unit> {
    pyProject.writeInterpreterToModule(interpreter)
    return PyResult.success(Unit)
  }

  override suspend fun syncInterpreterLibraries(projects: Sequence<EvoPyProject>) {
    PyInterpreterLibrarySync.getInstance(project).sync(projects)
  }

  private fun moduleOf(pyProject: PyProject): Module =
    checkNotNull(pyProject.platformModule) { "A project of the module host is on a module: $pyProject" }

  /**
   * An event for each change of the technologies that apply to [project]. The Python technology makes the main module a
   * Python project in a product with technologies, see [baseDirOf].
   */
  private fun technologyChanges(): Flow<Unit> = callbackFlow {
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(TechnologyFilter.TOPIC, TechnologyFilterListener { changed ->
      if (changed == project) trySend(Unit)
    })
    awaitClose()
  }
}

/**
 * The entities that a node comes from: the module (for its type and its dependencies, which hold its interpreter), its
 * facets, its roots. The `pyproject.toml` entity is checked apart, see [affectsWorkspaceLayout].
 */
private val NODE_ENTITIES: List<Class<out WorkspaceEntity>> = listOf(
  ModuleEntity::class.java,
  FacetEntity::class.java,
  ContentRootEntity::class.java,
  SourceRootEntity::class.java,
  ExcludeUrlEntity::class.java,
)

/**
 * Whether this change can change [ModuleHost.currentSnapshot]. The workspace membership moves on its own: a member dropped
 * from `[tool.uv.workspace]` and added back changes no module and no content root.
 */
private fun VersionedStorageChange.affectsPyProjects(): Boolean =
  NODE_ENTITIES.any { getChanges(it).isNotEmpty() } || changesInheritedSdk() || affectsWorkspaceLayout()

/**
 * Whether this change gives another project SDK while a module inherits it. The legacy flow reads that SDK as the
 * interpreter of the module.
 */
private fun VersionedStorageChange.changesInheritedSdk(): Boolean =
  getChanges(ProjectSettingsEntity::class.java).any { it.oldEntity?.projectSdk != it.newEntity?.projectSdk } &&
  storageAfter.entities<ModuleEntity>().any { module -> module.dependencies.any { it is InheritedSdkDependency } }
