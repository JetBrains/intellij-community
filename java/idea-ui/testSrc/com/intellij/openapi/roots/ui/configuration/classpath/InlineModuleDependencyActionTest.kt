// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.classpath

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.ModuleConfigurationStateImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootModel
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.roots.ui.configuration.ProjectStructureConfigurable
import com.intellij.openapi.roots.ui.configuration.createJavaModule
import com.intellij.openapi.roots.ui.configuration.restoreSharedModule
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class InlineModuleDependencyActionTest {
  private val projectFixture = javaSharedModuleProjectFixture()

  private val project: Project get() = projectFixture.get()
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    module = ModuleManager.getInstance(project).modules.single()
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking {
    try {
      withContext(Dispatchers.EDT) {
        ProjectStructureConfigurable.getInstance(project).context.modulesConfigurator.disposeUIResources()
      }
    }
    finally {
      restoreSharedModule(module)
    }
  }

  @Test
  fun `test inline module with module library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val newCreatedModule = createJavaModule(project, "My Module")

      val moduleLibrary = newCreatedModule.update { it.moduleLibraryTable.createLibrary("My Library") }

      val newModuleOrderEntry = module.update { it.addModuleOrderEntry(newCreatedModule) }

      val inlinedLibrary = module.update { modifiableRootModel ->
        val classPathPanel = setUpClasspathPanel(modifiableRootModel, newModuleOrderEntry)

        val action = InlineModuleDependencyAction(classPathPanel)
        action.actionPerformed(TestActionEvent.createTestEvent())

        val orderEntries = modifiableRootModel.moduleLibraryTable.libraries
        assertEquals(1, orderEntries.size)
        orderEntries.first()
      }

      assertNotSame(moduleLibrary, inlinedLibrary)
      assertEquals(moduleLibrary.name, inlinedLibrary.name)
    }
  }

  @Test
  fun `test inline module with project library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val newCreatedModule = createJavaModule(project, "My Module")

      val library = LibraryTablesRegistrar.getInstance().getLibraryTable(project).createLibrary("My Library")
      newCreatedModule.update {
        it.addLibraryEntry(library)
      }

      val newModuleOrderEntry = module.update { it.addModuleOrderEntry(newCreatedModule) }

      val inlinedLibrary = module.update { modifiableRootModel ->
        val classPathPanel = setUpClasspathPanel(modifiableRootModel, newModuleOrderEntry)

        val action = InlineModuleDependencyAction(classPathPanel)
        action.actionPerformed(TestActionEvent.createTestEvent())

        val orderEntries = modifiableRootModel.orderEntries.filterIsInstance<LibraryOrderEntry>()
        assertEquals(1, orderEntries.size)
        orderEntries.first()
      }

      assertSame(library, inlinedLibrary.library)
    }
  }

  @Test
  fun `test inline module with global library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val newCreatedModule = createJavaModule(project, "My Module")

      val globalLibraryEntry = newCreatedModule.update {
        it.addLibraryEntry(LibraryTablesRegistrar.getInstance().libraryTable.createLibrary("My Library"))
      }

      val newModuleOrderEntry = module.update { it.addModuleOrderEntry(newCreatedModule) }

      val inlinedLibrary = module.update { modifiableRootModel ->
        val classPathPanel = setUpClasspathPanel(modifiableRootModel, newModuleOrderEntry)

        val action = InlineModuleDependencyAction(classPathPanel)
        action.actionPerformed(TestActionEvent.createTestEvent())

        val orderEntries = modifiableRootModel.orderEntries.filterIsInstance<LibraryOrderEntry>()
        assertEquals(1, orderEntries.size)
        orderEntries.first()
      }

      assertSame(globalLibraryEntry.library, inlinedLibrary.library)

      runWriteAction {
        LibraryTablesRegistrar.getInstance().libraryTable.removeLibrary(globalLibraryEntry.library!!)
      }
    }
  }

  @Test
  fun `test inline module with submodule`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      doTestInlineModuleWithSubModule(DependencyScope.COMPILE)
    }
  }

  @Test
  fun `test inline module with submodule with runtime scope`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      doTestInlineModuleWithSubModule(DependencyScope.RUNTIME)
    }
  }

  private fun doTestInlineModuleWithSubModule(scope: DependencyScope) {
    val newCreatedModule = createJavaModule(project, "My Module")
    val submodule = createJavaModule(project, "My Submodule")

    val submoduleEntry = newCreatedModule.update { it.addModuleOrderEntry(submodule) }

    val moduleOrderEntry = module.update { it.addModuleOrderEntry(newCreatedModule).also { dep -> dep.scope = scope } }

    val inlinedModule = module.update { modifiableRootModel ->
      val classPathPanel = setUpClasspathPanel(modifiableRootModel, moduleOrderEntry)

      val action = InlineModuleDependencyAction(classPathPanel)
      action.actionPerformed(TestActionEvent.createTestEvent())

      val orderEntries = modifiableRootModel.orderEntries
      assertEquals(3, orderEntries.size)
      orderEntries.filterIsInstance<ModuleOrderEntry>().first()
    }

    assertEquals(submoduleEntry.moduleName, inlinedModule.moduleName)
    assertEquals(scope, inlinedModule.scope)
  }

  private fun setUpClasspathPanel(modifiableRootModel: ModifiableRootModel, entryToSelect: ModuleOrderEntry): ClasspathPanelImpl {
    val moduleConfigurationState = object : ModuleConfigurationStateImpl(project, ProjectStructureConfigurable.getInstance(project).context.modulesConfigurator) {
      override fun getModifiableRootModel(): ModifiableRootModel = modifiableRootModel
      override fun getCurrentRootModel(): ModuleRootModel = modifiableRootModel
    }
    return ClasspathPanelImpl(moduleConfigurationState).apply { selectOrderEntry(entryToSelect) }
  }

  private fun <T> Module.update(updater: (ModifiableRootModel) -> T): T {
    var orderCapture: T? = null
    ModuleRootModificationUtil.updateModel(this) {
      orderCapture = updater(it)
    }
    return orderCapture ?: error("Entry not initialized")
  }
}

