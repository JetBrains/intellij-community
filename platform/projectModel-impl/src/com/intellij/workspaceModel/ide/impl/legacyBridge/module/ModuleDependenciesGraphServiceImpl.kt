// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.legacyBridge.module

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleDependencyItem
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.CachedValue
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.projectModel.ModuleDependenciesGraph
import com.intellij.projectModel.ModuleDependenciesGraphService
import com.intellij.workspaceModel.ide.legacyBridge.findModule
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity

internal class ModuleDependenciesGraphServiceImpl(private val project: Project): ModuleDependenciesGraphService {

  private val workspaceModel: WorkspaceModelInternal = WorkspaceModel.getInstance(project) as WorkspaceModelInternal

  override fun getModuleDependenciesGraph(): ModuleDependenciesGraph {
    val loaded = workspaceModel.entityStorage.cachedValue(loadedDependentsGraph)
    val unloaded = workspaceModel.unloadedEntitiesStorage.cachedValue(unloadedDirectDependentsGraph)
    return CompositeModuleDependenciesGraph(loaded, unloaded, project)
  }

  override fun getDependantModules(file: VirtualFile): List<Module> {
    val fileIndex = ProjectFileIndex.getInstance(project)
    val snapshot = workspaceModel.currentSnapshot
    val graph = getModuleDependenciesGraph()
    val dependants = HashSet<ModuleEntity>()
    if (fileIndex.isInSourceContent(file)) {
      val module = fileIndex.getModuleForFile(file)?.findModuleEntity(snapshot)
      if (module != null) {
        dependants.add(module)
        dependants.addAll(graph.getModuleDependants(module))
      }
    }
    for (library in fileIndex.findContainingLibraries(file)) {
      dependants.addAll(graph.getAllLibraryOrSdkDependants(library.symbolicId))
    }
    for (sdk in fileIndex.findContainingSdks(file)) {
      dependants.addAll(graph.getAllLibraryOrSdkDependants(sdk.symbolicId))
    }
    return dependants.mapNotNull { it.findModule(snapshot) }.sortedBy { it.name }
  }

  override fun getDependenciesWithFile(module: Module, file: VirtualFile): List<ModuleDependencyItem> {
    val fileIndex = ProjectFileIndex.getInstance(project)
    val snapshot = workspaceModel.currentSnapshot
    val moduleEntity = module.findModuleEntity(snapshot) ?: return emptyList()
    val libraries = fileIndex.findContainingLibraries(file).mapTo(HashSet()) { it.symbolicId }
    val sdks = fileIndex.findContainingSdks(file).mapTo(HashSet()) { it.symbolicId }
    val owner = if (fileIndex.isInSourceContent(file)) fileIndex.getModuleForFile(file)?.findModuleEntity(snapshot)?.symbolicId else null
    if (libraries.isEmpty() && sdks.isEmpty() && owner == null) return emptyList()

    val exporters by lazy(LazyThreadSafetyMode.NONE) {
      if (owner == null && libraries.isEmpty()) emptySet()
      else workspaceModel.entityStorage.cachedValue(loadedDependentsGraph).exporters(owner, libraries)
    }
    return moduleEntity.dependencies.filter { dependency ->
      when (dependency) {
        is LibraryDependency -> dependency.library in libraries
        is SdkDependency -> dependency.sdk in sdks
        is InheritedSdkDependency -> sdks.any { isProjectSdk(project, it) }
        is ModuleDependency -> dependency.module == owner || dependency.module in exporters
        is ModuleSourceDependency -> moduleEntity.symbolicId == owner
      }
    }
  }

  private data class ModuleDependencyEdge(
    val dependent: ModuleEntity,
    val exported: Boolean,
  )

  private class LoadedDependents(
    val moduleDirectDependents: Map<ModuleId, List<ModuleDependencyEdge>>,
    val libraryDependents: Map<SymbolicEntityId<*>, Map<ModuleId, Int>>,
    val libraryDirectDependents: Map<SymbolicEntityId<*>, List<ModuleDependencyEdge>>,
    val inheritedSdkDependents: List<ModuleEntity>,
  ) {
    fun exporters(owner: ModuleId?, libraries: Set<LibraryId>): Set<ModuleId> {
      val result = HashSet<ModuleId>()
      val queue = ArrayDeque<ModuleId>()
      fun enqueue(module: ModuleId) {
        if (result.add(module)) queue.add(module)
      }

      if (owner != null) enqueue(owner)
      for (library in libraries) {
        for (edge in libraryDirectDependents[library].orEmpty()) {
          if (edge.exported) enqueue(edge.dependent.symbolicId)
        }
      }
      while (queue.isNotEmpty()) {
        for (edge in moduleDirectDependents[queue.removeFirst()].orEmpty()) {
          if (edge.exported) enqueue(edge.dependent.symbolicId)
        }
      }
      return result
    }
  }

  private class UnloadedDirectDependents(
    val moduleDirectDependents: Map<ModuleId, List<ModuleEntity>>,
  )

  private class CompositeModuleDependenciesGraph(
    private val loaded: LoadedDependents,
    private val unloaded: UnloadedDirectDependents,
    private val project: Project,
  ) : ModuleDependenciesGraph {

    override fun getLibraryOrSdkDependants(libraryOrSdk: SymbolicEntityId<*>): Map<ModuleId, Int> {
      return loaded.libraryDependents[libraryOrSdk] ?: emptyMap()
    }

    override fun getAllLibraryOrSdkDependants(libraryOrSdk: SymbolicEntityId<*>): Collection<ModuleEntity> {
      val result = HashSet<ModuleEntity>()
      val exporters = HashSet<ModuleEntity>()
      for (edge in loaded.libraryDirectDependents[libraryOrSdk].orEmpty()) {
        result.add(edge.dependent)
        if (edge.exported) exporters.add(edge.dependent)
      }
      if (exporters.isNotEmpty()) collectModuleDependants(exporters, result)
      if (libraryOrSdk is SdkId && isProjectSdk(project, libraryOrSdk)) {
        result.addAll(loaded.inheritedSdkDependents)
      }
      return result
    }

    override fun getModuleDependants(module: ModuleEntity): Collection<ModuleEntity> {
      val result = HashSet<ModuleEntity>()
      collectModuleDependants(hashSetOf(module), result)
      return result
    }

    private fun collectModuleDependants(queued: MutableSet<ModuleEntity>, result: MutableSet<ModuleEntity>) {
      val queue = ArrayDeque(queued)
      while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        val edges = loaded.moduleDirectDependents[current.symbolicId] ?: continue

        for (edge in edges) {
          result.add(edge.dependent)
          // An edge that is not exported can add a dependant to the result, so the queue has its own set.
          if (edge.exported && queued.add(edge.dependent)) {
            queue.add(edge.dependent)
          }
        }
      }
    }

    override fun getModuleUnloadedDependents(module: ModuleEntity): Collection<ModuleEntity> {
      if (unloaded.moduleDirectDependents.isEmpty()) return emptyList()

      val result = LinkedHashSet<ModuleEntity>()
      val visited = HashSet<ModuleEntity>()
      val queue = ArrayDeque<ModuleEntity>()

      queue.add(module)
      visited.add(module)
      while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        unloaded.moduleDirectDependents[current.symbolicId]?.let {
          result.addAll(it)
        }

        val edges = loaded.moduleDirectDependents[current.symbolicId] ?: continue
        for (edge in edges) {
          if (edge.exported && visited.add(edge.dependent)) {
            queue.add(edge.dependent)
          }
        }
      }
      return result
    }
  }

  companion object {
    private val loadedDependentsGraph = CachedValue { storage -> buildLoadedDependents(storage) }
    private val unloadedDirectDependentsGraph = CachedValue { storage -> buildUnloadedDirectDependents(storage) }

    private fun isProjectSdk(project: Project, sdk: SdkId): Boolean {
      val rootManager = ProjectRootManager.getInstance(project)
      return sdk.name == rootManager.projectSdkName && sdk.type == rootManager.projectSdkTypeName
    }

    private fun buildLoadedDependents(storage: EntityStorage): LoadedDependents {
      val dependentsMap = HashMap<ModuleId, MutableList<ModuleDependencyEdge>>()
      val libraryDependentsMap = HashMap<SymbolicEntityId<*>, MutableMap<ModuleId, Int>>()
      val libraryDirectDependentsMap = HashMap<SymbolicEntityId<*>, MutableList<ModuleDependencyEdge>>()
      val inheritedSdkDependents = ArrayList<ModuleEntity>()

      for (module in storage.entities(ModuleEntity::class.java)) {
        module.dependencies.forEachIndexed { index, dep ->
          when (dep) {
            is ModuleDependency -> {
              dependentsMap
                .computeIfAbsent(dep.module) { mutableListOf() }
                .add(ModuleDependencyEdge(module, dep.exported))
            }
            is LibraryDependency -> {
              libraryDependentsMap.computeIfAbsent(dep.library) { HashMap() }
                .putIfAbsent(module.symbolicId, index)
              libraryDirectDependentsMap.computeIfAbsent(dep.library) { mutableListOf() }
                .add(ModuleDependencyEdge(module, dep.exported))
            }
            is SdkDependency -> {
              libraryDependentsMap.computeIfAbsent(dep.sdk) { HashMap() }
                .putIfAbsent(module.symbolicId, index)
              libraryDirectDependentsMap.computeIfAbsent(dep.sdk) { mutableListOf() }
                .add(ModuleDependencyEdge(module, false))
            }
            is InheritedSdkDependency -> inheritedSdkDependents.add(module)
            else -> {}
          }
        }
      }

      return LoadedDependents(dependentsMap, libraryDependentsMap, libraryDirectDependentsMap, inheritedSdkDependents)
    }

    private fun buildUnloadedDirectDependents(storage: EntityStorage): UnloadedDirectDependents {
      val moduleDirectDependents = HashMap<ModuleId, MutableList<ModuleEntity>>()
      for (unloadedModule in storage.entities(ModuleEntity::class.java)) {
        for (dep in unloadedModule.dependencies) {
          if (dep is ModuleDependency) {
            moduleDirectDependents
              .computeIfAbsent(dep.module) { mutableListOf() }
              .add(unloadedModule)
          }
        }
      }
      return UnloadedDirectDependents(moduleDirectDependents)
    }
  }
}
