// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("SharedJavaModuleTestUtil")
package com.intellij.openapi.roots.ui.configuration

import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.project.stateStore
import com.intellij.testFramework.IndexingTestUtil
import org.jetbrains.annotations.TestOnly

/**
 * Creates a Java module [moduleName] in the project directory, as `createModule` of `JavaModuleTestCase` does.
 * [restoreSharedModule] disposes it after the test.
 */
@TestOnly
internal fun createJavaModule(project: Project, moduleName: String): Module {
  val moduleFile = project.stateStore.projectBasePath.resolve(moduleName + ModuleFileType.DOT_DEFAULT_EXTENSION)
  val module = WriteAction.computeAndWait<Module, RuntimeException> {
    ModuleManager.getInstance(project).newModule(moduleFile, JavaModuleType.getModuleType().id)
  }
  IndexingTestUtil.waitUntilIndexesAreReady(project)
  return module
}

/**
 * Restores the module of a project that all the tests of a class share, after a test.
 * It disposes each other module, removes the library and module dependencies of [module], and removes the project libraries.
 */
@TestOnly
internal fun restoreSharedModule(module: Module) {
  val project = module.project
  ModuleRootModificationUtil.updateModel(module) { model ->
    for (entry in model.orderEntries) {
      if (entry is LibraryOrderEntry || entry is ModuleOrderEntry) {
        model.removeOrderEntry(entry)
      }
    }
  }
  WriteAction.runAndWait<RuntimeException> {
    val moduleManager = ModuleManager.getInstance(project)
    for (other in moduleManager.modules) {
      if (other != module) {
        moduleManager.disposeModule(other)
      }
    }
    val libraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
    for (library in libraryTable.libraries) {
      libraryTable.removeLibrary(library)
    }
  }
}
