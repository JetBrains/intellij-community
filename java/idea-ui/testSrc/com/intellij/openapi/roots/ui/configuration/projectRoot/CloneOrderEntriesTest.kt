// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots.ui.configuration.projectRoot

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.roots.ui.configuration.createJavaModule
import com.intellij.openapi.roots.ui.configuration.restoreSharedModule
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class CloneOrderEntriesTest {
  companion object {
    private val projectFixture = javaSharedModuleProjectFixture()
  }

  private val project: Project get() = projectFixture.get()
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    module = ModuleManager.getInstance(project).modules.single()
  }

  @AfterEach
  fun tearDown() {
    restoreSharedModule(module)
  }

  @Test
  fun `test copied jdk and module source`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val copyToModifiableModel = ModuleRootManager.getInstance(createJavaModule(project, "Copy To Module")).modifiableModel
      val originalModifiableModel = ModuleRootManager.getInstance(module).modifiableModel

      val path = originalModifiableModel.module.moduleNioFile

      // Tested methods
      val builder = ModuleStructureConfigurable.CopiedModuleBuilder(originalModifiableModel, path, project)
      builder.setupRootModel(copyToModifiableModel)

      originalModifiableModel.commit()
      copyToModifiableModel.commit()

      val originalOrderEntries = originalModifiableModel.orderEntries
      val copiedOrderEntries = copyToModifiableModel.orderEntries

      assertThat(copiedOrderEntries).hasSize(2)

      val originalSdk = originalOrderEntries.filterIsInstance<JdkOrderEntry>().first()
      val copiedSdk = copiedOrderEntries.filterIsInstance<JdkOrderEntry>().first()

      assertEquals(originalSdk.jdk, copiedSdk.jdk)

      val originalModuleSource = originalOrderEntries.filterIsInstance<ModuleSourceOrderEntry>().first()
      val copiedModuleSource = copiedOrderEntries.filterIsInstance<ModuleSourceOrderEntry>().first()

      assertEquals(originalModuleSource.presentableName, copiedModuleSource.presentableName)
    }
  }

  @Test
  fun `test copy module with module library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val copyToModifiableModel = ModuleRootManager.getInstance(createJavaModule(project, "Copy To Module")).modifiableModel

      val modifiableRootModel = ModuleRootManager.getInstance(module).modifiableModel
      val library = modifiableRootModel.moduleLibraryTable.createLibrary("My Library") as LibraryEx
      val path = modifiableRootModel.module.moduleNioFile

      // Tested methods
      val builder = ModuleStructureConfigurable.CopiedModuleBuilder(modifiableRootModel, path, project)
      builder.setupRootModel(copyToModifiableModel)

      modifiableRootModel.commit()
      copyToModifiableModel.commit()

      val copiedOrderEntries = copyToModifiableModel.moduleLibraryTable.libraries

      assertEquals(1, copiedOrderEntries.size)

      assertNotSame(library, copiedOrderEntries.first())
      assertEquals(library.name, copiedOrderEntries.first().name)
    }
  }

  @Test
  fun `test copy module with project library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val projectLibrary = LibraryTablesRegistrar.getInstance().getLibraryTable(project).createLibrary("My Library")
      val copyToModifiableModel = ModuleRootManager.getInstance(createJavaModule(project, "My Module")).modifiableModel
      ModuleRootModificationUtil.updateModel(module) {
        it.addLibraryEntry(projectLibrary)
      }

      val modifiableRootModel = ModuleRootManager.getInstance(module).modifiableModel
      val path = modifiableRootModel.module.moduleNioFile

      // Tested methods
      val builder = ModuleStructureConfigurable.CopiedModuleBuilder(modifiableRootModel, path, project)
      builder.setupRootModel(copyToModifiableModel)

      copyToModifiableModel.commit()
      modifiableRootModel.commit()

      val originalOrderEntries = modifiableRootModel.orderEntries.filterIsInstance<LibraryOrderEntry>()
      val copiedOrderEntries = copyToModifiableModel.orderEntries.filterIsInstance<LibraryOrderEntry>()

      assertEquals(1, copiedOrderEntries.size)

      assertSame(projectLibrary, copiedOrderEntries.first().library)
      assertNotSame(originalOrderEntries.first(), copiedOrderEntries.first())
    }
  }

  @Test
  fun `test copy module with global library`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val copyToModifiableModel = ModuleRootManager.getInstance(createJavaModule(project, "My Module")).modifiableModel

      val globalLibraryTable = LibraryTablesRegistrar.getInstance().libraryTable
      val globalLibrary = globalLibraryTable.createLibrary("My Library")

      ModuleRootModificationUtil.updateModel(module) {
        it.addLibraryEntry(globalLibrary)
      }

      val modifiableRootModel = ModuleRootManager.getInstance(module).modifiableModel
      val path = modifiableRootModel.module.moduleNioFile

      // Tested methods
      val builder = ModuleStructureConfigurable.CopiedModuleBuilder(modifiableRootModel, path, project)
      builder.setupRootModel(copyToModifiableModel)

      copyToModifiableModel.commit()
      modifiableRootModel.commit()

      val originalOrderEntries = modifiableRootModel.orderEntries.filterIsInstance<LibraryOrderEntry>()
      val copiedOrderEntries = copyToModifiableModel.orderEntries.filterIsInstance<LibraryOrderEntry>()

      assertEquals(1, copiedOrderEntries.size)

      assertSame(globalLibrary, copiedOrderEntries.first().library)
      assertNotSame(originalOrderEntries.first(), copiedOrderEntries.first())

      runWriteAction {
        globalLibraryTable.removeLibrary(globalLibrary)
      }
    }
  }

  @Test
  fun `test copy module with module`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val mainModule = createJavaModule(project, "Copy To Model")
      val depModule = createJavaModule(project, "My Module")
      val copyToModifiableModel = ModuleRootManager.getInstance(mainModule).modifiableModel

      ModuleRootModificationUtil.updateModel(module) {
        it.addModuleOrderEntry(depModule)
      }

      val modifiableRootModel = ModuleRootManager.getInstance(module).modifiableModel
      val path = modifiableRootModel.module.moduleNioFile

      // Tested methods
      val builder = ModuleStructureConfigurable.CopiedModuleBuilder(modifiableRootModel, path, project)
      builder.setupRootModel(copyToModifiableModel)

      copyToModifiableModel.commit()
      modifiableRootModel.commit()

      val originalOrderEntries = modifiableRootModel.orderEntries
      val copiedOrderEntries = copyToModifiableModel.orderEntries

      assertEquals(originalOrderEntries.size, copiedOrderEntries.size)

      val originalModule = originalOrderEntries.filterIsInstance<ModuleOrderEntry>().first()
      val copiedModule = copiedOrderEntries.filterIsInstance<ModuleOrderEntry>().first()

      assertNotSame(originalModule, copiedModule)
      assertEquals(originalModule.module, copiedModule.module)
      assertEquals(originalModule.scope, copiedModule.scope)
    }
  }
}
