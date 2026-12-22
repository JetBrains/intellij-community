// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.module

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.psi.PsiElement
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibraryEntitySource
import com.intellij.python.pyproject.model.evolution.storedInterpreterReferenceOf
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.intellij.python.pyproject.model.internal.graph.ToolMembership
import com.intellij.python.pyproject.model.internal.host.FileOwner
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.python.pyproject.model.internal.pyProject.baseDirOf
import com.intellij.python.pyproject.model.internal.pyProject.baseDirOfRoots
import com.intellij.python.pyproject.model.internal.pyProject.pathOrNull
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.workspaceModel.ide.legacyBridge.findModule
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import java.nio.file.Path

/**
 * A view of one [storage] of the workspace model, at [version]. A module is a Python project by the rule of
 * [baseDirOf]. A question about one module reads only the entity of that module, so it costs no scan of the modules.
 *
 * The node of a project holds the roots of the module without the source roots of its interpreter, see
 * [PyInterpreterLibraryEntitySource]. So a write of the interpreter roots gives an equal graph. The tools and the
 * dependencies come from the `pyproject.toml` entity of the module. A module without that entity keeps the module
 * dependencies of the user.
 */
internal class ModuleHostSnapshot(
  private val project: Project,
  private val storage: EntityStorage,
  override val version: HostVersion,
) : HostSnapshot {
  /** A module entity that is a Python project at [baseDir], with its [module] of the platform. */
  private class Found(val entity: ModuleEntity, val baseDir: Path, val module: Module) {
    val key: NodeKey get() = NodeKey.Module(entity.symbolicId)
  }

  override fun read(): HostRead {
    val found = storage.entities<ModuleEntity>().mapNotNull(::found).toList()
    return HostRead(version, PyProjectGraph(found.map { it.node() }), found.associate { it.key to it.pyProject() })
  }

  /** In the order of the module entities, which is the order of the modules of the project. */
  override fun pyProjects(): List<PyProject> = storage.entities<ModuleEntity>().mapNotNull(::found).map { it.pyProject() }.toList()

  override fun nodeOf(pyProject: PyProject): PyProjectNode? = found(pyProject)?.node()

  override fun pyProjectOf(key: NodeKey): PyProject? = found(key)?.pyProject()

  override fun pyProjectOf(module: Module): PyProject? = entityOf(module)?.let(::found)?.pyProject()

  override fun candidateOf(module: Module): PyProject? {
    val entity = entityOf(module) ?: return null
    return baseDirOfRoots(entity)?.let { pyProjectOf(it, module) }
  }

  /** Each name is resolved alone and not through all the projects, because code insight asks on each walk of the roots. */
  override fun dependenciesOf(pyProject: PyProject): List<PyProject> =
    found(pyProject)?.entity?.let(::dependencyKeysOf).orEmpty().mapNotNull { pyProjectOf(it) }

  override fun pyProjectTomlDirOf(pyProject: PyProject): Path? = found(pyProject)?.entity?.pyProjectTomlEntity?.dirWithToml?.pathOrNull()

  override fun ownerOf(file: VirtualFile): FileOwner = ownerOf(ModuleUtilCore.findModuleForFile(file, project))

  override fun ownerOf(element: PsiElement): FileOwner = ownerOf(ModuleUtilCore.findModuleForPsiElement(element))

  override fun rootFilesOf(pyProject: PyProject): PyProjectRootFiles =
    ModuleRootFiles(checkNotNull(pyProject.platformModule) { "A project of the module host is on a module: $pyProject" })

  /** A project lives as long as its module. */
  override fun isValid(pyProject: PyProject): Boolean = pyProject.platformModule?.isDisposed == false

  private fun ownerOf(module: Module?): FileOwner = module?.let(FileOwner::Module) ?: FileOwner.None

  private fun entityOf(module: Module): ModuleEntity? = if (module.isDisposed) null else module.findModuleEntity(storage)

  private fun found(pyProject: PyProject): Found? = pyProject.platformModule?.let(::entityOf)?.let(::found)

  private fun found(key: NodeKey): Found? = (key as? NodeKey.Module)?.let { storage.resolve(it.id) }?.let(::found)

  private fun found(entity: ModuleEntity): Found? {
    val baseDir = baseDirOf(entity, project) ?: return null
    val module = entity.findModule(storage) ?: return null
    return Found(entity, baseDir, module)
  }

  private fun Found.pyProject(): PyProject = pyProjectOf(baseDir, module)

  @OptIn(PyInternalExecApi::class)
  private fun pyProjectOf(baseDir: Path, module: Module): PyProject = PyProject(baseDir, project, module.name, module)

  private fun Found.node(): PyProjectNode {
    val tomlEntity = entity.pyProjectTomlEntity
    return PyProjectNode(
      key = key,
      baseDir = baseDir,
      name = entity.name,
      contentRoots = entity.contentRoots.pathsOf { it.url },
      sourceRoots = entity.contentRoots.flatMap { root -> root.sourceRoots.filter { it.entitySource != PyInterpreterLibraryEntitySource } }.pathsOf { it.url },
      excludedRoots = entity.contentRoots.flatMap { it.excludedUrls }.pathsOf { it.url },
      dependencies = dependencyKeysOf(entity),
      tools = tomlEntity?.participatedTools.orEmpty().map { (tool, root) -> ToolMembership(tool, root?.let(NodeKey::Module)) },
      interpreter = project.storedInterpreterReferenceOf(entity, storage),
      pyProjectTomlDir = tomlEntity?.dirWithToml?.pathOrNull(),
    )
  }
}

/** The keys of the modules that [module] depends on: the dependencies of its `pyproject.toml`, else its module dependencies. */
private fun dependencyKeysOf(module: ModuleEntity): Set<NodeKey> {
  val declared = module.pyProjectTomlEntity?.dependencies ?: module.dependencies.filterIsInstance<ModuleDependency>().map { it.module.name }
  return declared.filter { it != module.name }.mapTo(LinkedHashSet()) { NodeKey.Module(ModuleId(it)) }
}

/** The local paths of these entities. A URL that is no valid local path is left out, as [baseDirOf] leaves it out. */
private fun <T> Iterable<T>.pathsOf(url: (T) -> VirtualFileUrl): Set<Path> = mapNotNullTo(LinkedHashSet()) { url(it).pathOrNull() }
