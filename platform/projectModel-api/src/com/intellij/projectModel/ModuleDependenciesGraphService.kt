// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.projectModel

import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.workspace.jps.entities.ModuleDependencyItem
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.SymbolicEntityId
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface ModuleDependenciesGraphService {

  companion object {
    @JvmStatic
    fun getInstance(project: Project): ModuleDependenciesGraphService = project.service()
  }

  fun getModuleDependenciesGraph(): ModuleDependenciesGraph

  /**
   * Returns each module that has [file] in its dependencies, in the order of the module names.
   * These are the modules for which [getDependenciesWithFile] is not empty.
   */
  fun getDependantModules(file: VirtualFile): List<Module>

  /**
   * Returns the dependencies of [module] that give [file] to the module, in the order of the dependencies.
   *
   * A library dependency gives the files of its library. An SDK dependency gives the files of its SDK.
   * A module dependency gives the source files of its module and each file that this module exports.
   * A module exports the files of its exported library dependencies and of its exported module dependencies.
   * The module source dependency gives the source files of [module].
   *
   * The function does not ask [com.intellij.openapi.roots.OrderEnumerationHandler].
   * It follows the exported dependencies of a module also when a handler of the module turns the recursion off.
   */
  fun getDependenciesWithFile(module: Module, file: VirtualFile): List<ModuleDependencyItem>
}

@ApiStatus.Internal
interface ModuleDependenciesGraph {
  /**
   * Returns [ModuleEntity]s which depend on the given module taking into account exported dependencies.
   */
  fun getModuleDependants(module: ModuleEntity): Collection<ModuleEntity>

  /**
   * Returns each module that depends on [libraryOrSdk], with the order number of that dependency.
   */
  fun getLibraryOrSdkDependants(libraryOrSdk: SymbolicEntityId<*>): Map<ModuleId, Int>

  /**
   * Returns each module that has [libraryOrSdk] in its dependencies.
   *
   * A module has a library as its own dependency, or through a module that exports the library.
   * A module has an SDK as its own dependency. A module that inherits the project SDK has the project SDK.
   */
  fun getAllLibraryOrSdkDependants(libraryOrSdk: SymbolicEntityId<*>): Collection<ModuleEntity>

  /**
   * Returns unloaded [ModuleEntity]s that transitively depend on [module].
   */
  fun getModuleUnloadedDependents(module: ModuleEntity): Collection<ModuleEntity>
}