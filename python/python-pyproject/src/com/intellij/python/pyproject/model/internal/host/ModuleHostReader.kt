// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.openapi.application.ApplicationManager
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
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ProjectSettingsEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibraryEntitySource
import com.intellij.python.pyproject.model.evolution.storedInterpreterReferenceOf
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.intellij.python.pyproject.model.internal.graph.ToolMembership
import com.intellij.python.pyproject.model.internal.pyProject.baseDirOf
import com.intellij.python.pyproject.model.internal.workspaceBridge.affectsWorkspaceLayout
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.python.pytools.common.FusId
import com.intellij.workspaceModel.ide.legacyBridge.findModule
import com.intellij.workspaceModel.ide.toPath
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Reads the Python projects from the modules of the workspace model.
 *
 * A module is a project by the rule of [baseDirOf]. The node of a project holds the roots of the module without the
 * source roots of its interpreter, see [PyInterpreterLibraryEntitySource]. So a write of the interpreter roots gives an
 * equal graph. The tools and the dependencies come from the `pyproject.toml` entity of the module. A module without
 * that entity keeps the module dependencies of the user.
 */
internal class ModuleHostReader(private val project: Project) : HostReader {
  override fun read(): HostRead {
    // The cast is the sanctioned way to reach this API, as in `ModuleWriter`. The pointer holds the version and the
    // storage of one state, so the graph is the graph at that version.
    val pointer = (project.workspaceModel as WorkspaceModelInternal).entityStorage.pointer
    val storage = pointer.storage
    val nodes = ArrayList<PyProjectNode>()
    val modules = LinkedHashMap<NodeKey, Module>()
    for (entity in storage.entities<ModuleEntity>()) {
      val baseDir = baseDirOf(entity, project) ?: continue
      val module = entity.findModule(storage) ?: continue
      val node = nodeOf(entity, baseDir, storage)
      nodes += node
      modules[node.key] = module
    }
    return HostRead(HostVersion(pointer.version), PyProjectGraph(nodes), modules)
  }

  override fun version(): HostVersion = HostVersion((project.workspaceModel as WorkspaceModelInternal).entityStorage.version)

  override val changes: Flow<Unit>
    get() = merge(
      project.workspaceModel.eventLog.filter { it.affectsPyProjects() }.map { },
      technologyChanges(),
    )

  private fun nodeOf(module: ModuleEntity, baseDir: Path, storage: EntityStorage): PyProjectNode {
    val tomlEntity = module.pyProjectTomlEntity
    val declared = tomlEntity?.dependencies ?: module.dependencies.filterIsInstance<ModuleDependency>().map { it.module.name }
    return PyProjectNode(
      key = NodeKey.Module(module.symbolicId),
      baseDir = baseDir,
      name = module.name,
      contentRoots = module.contentRoots.pathsOf { it.url },
      sourceRoots = module.contentRoots.flatMap { root -> root.sourceRoots.filter { it.entitySource != PyInterpreterLibraryEntitySource } }.pathsOf { it.url },
      excludedRoots = module.contentRoots.flatMap { it.excludedUrls }.pathsOf { it.url },
      dependencies = (declared - module.name).mapTo(LinkedHashSet()) { NodeKey.Module(ModuleId(it)) },
      // The entity names a tool by `ToolId`. Its value is the `FusId` of the tool.
      tools = tomlEntity?.participatedTools.orEmpty().map { (tool, root) -> ToolMembership(FusId(tool.id), root?.let(NodeKey::Module)) },
      interpreter = project.storedInterpreterReferenceOf(module, storage),
    )
  }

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
 * Whether this change can change [ModuleHostReader.read]. The workspace membership moves on its own: a member dropped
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

/** The local paths of these entities. A URL that is no valid local path is left out, as [baseDirOf] leaves it out. */
private fun <T> Iterable<T>.pathsOf(url: (T) -> VirtualFileUrl): Set<Path> = mapNotNullTo(LinkedHashSet()) {
  try {
    url(it).toPath()
  }
  catch (_: InvalidPathException) {
    null
  }
}
