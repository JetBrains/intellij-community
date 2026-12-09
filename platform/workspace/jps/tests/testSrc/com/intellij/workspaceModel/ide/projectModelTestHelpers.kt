// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModifiableModuleModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.Library
import com.intellij.project.stateStore
import com.intellij.testFramework.IndexingTestUtil

/**
 * Creates a module of the [EmptyModuleType] type with the `<project base dir>/<name>/<name>.iml` file in [moduleModel].
 * The caller commits [moduleModel].
 */
internal fun Project.createModule(name: String, moduleModel: ModifiableModuleModel): Module {
  return moduleModel.newModule(stateStore.projectBasePath.resolve("$name/$name.iml"), EmptyModuleType.EMPTY_MODULE).also {
    IndexingTestUtil.waitUntilIndexesAreReady(this)
  }
}

/**
 * Renames [module] to [newName] through the modifiable module model of the project.
 */
internal fun Project.renameModule(module: Module, newName: String) {
  val model = runReadAction { ModuleManager.getInstance(this).getModifiableModel() }
  model.renameModule(module, newName)
  runWriteActionAndWait { model.commit() }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Renames [library] to [newName].
 */
internal fun Project.renameLibrary(library: Library, newName: String) {
  modifyLibrary(library) {
    it.name = newName
  }
}

/**
 * Applies [action] to the modifiable model of [library], and commits the model in a write action.
 */
internal fun Project.modifyLibrary(library: Library, action: (LibraryEx.ModifiableModelEx) -> Unit) {
  val model = library.modifiableModel as LibraryEx.ModifiableModelEx
  action(model)
  runWriteActionAndWait { model.commit() }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}
