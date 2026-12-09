// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.LibraryProperties
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.roots.libraries.PersistentLibraryKind
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryPropertiesEntity
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.workspaceModel.ide.legacyBridge.ModuleBridge
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class LibraryPropertiesTest {
  private val tempDir by tempPathFixture()

  @TestDisposable
  lateinit var testDisposable: Disposable

  private lateinit var project: Project
  private val antLibraryName = "ant-lib"
  private val kindId = "testLibraryProperties"
  private val propertyData = "ant-lib-property"
  private val libraryProperty = object : PersistentLibraryKind<TestLibraryProperties>(kindId) {
    override fun createDefaultProperties(): TestLibraryProperties = TestLibraryProperties(propertyData)
  }

  @BeforeEach
  fun prepareProject() {
    project = createEmptyTestProject(tempDir, testDisposable)
  }

  @AfterEach
  fun tearDown() {
    PersistentLibraryKind.unregisterKind(libraryProperty)
  }

  @Test
  fun `test project library properties save`() {
    val elementAsString = "<properties data=\"$propertyData\" />"

    WriteCommandAction.runWriteCommandAction(project) {
      val projectLibraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
      projectLibraryTable.modifiableModel.let { projectLibTableModel ->
        projectLibTableModel.createLibrary(antLibraryName, libraryProperty)
        projectLibTableModel.commit()
      }

      WorkspaceModel.getInstance(project).currentSnapshot.entities(LibraryPropertiesEntity::class.java).forEach {
        assertEquals(kindId, it.library.typeId?.name)
        assertEquals(elementAsString, it.propertiesXmlTag)
      }

      projectLibraryTable.libraryIterator.forEach {
        assertEquals(propertyData, ((it as LibraryEx).properties as TestLibraryProperties).data)
      }
    }
  }

  @Test
  fun `test module library properties save`() = WriteCommandAction.runWriteCommandAction(project) {
    val moduleName = "build"
    val elementAsString = "<properties data=\"$propertyData\" />"

    val moduleFile = File(project.basePath, "$moduleName.iml")
    val module = ModuleManager.getInstance(project).getModifiableModel().let { moduleModel ->
      val module = moduleModel.newModule(moduleFile.path, EmptyModuleType.EMPTY_MODULE) as ModuleBridge
      moduleModel.commit()
      module
    }

    val moduleRootManager = ModuleRootManager.getInstance(module)
    moduleRootManager.modifiableModel.let { rootModel ->
      rootModel.moduleLibraryTable.modifiableModel.let {
        it.createLibrary(antLibraryName, libraryProperty)
        it.commit()
      }
      rootModel.commit()
    }

    WorkspaceModel.getInstance(project).currentSnapshot.entities(LibraryPropertiesEntity::class.java).forEach {
      assertEquals(antLibraryName, it.library.name)
      assertEquals(kindId, it.library.typeId?.name)
      assertEquals(elementAsString, it.propertiesXmlTag)
    }

    moduleRootManager.modifiableModel.let { rootModel ->
      rootModel.moduleLibraryTable.libraryIterator.forEach {
        assertEquals(antLibraryName, it.name)
        assertEquals(propertyData, ((it as LibraryEx).properties as TestLibraryProperties).data)
      }
      rootModel.dispose()
    }
  }
}

private class TestLibraryProperties(@get:Attribute("data") var data: String = "") : LibraryProperties<TestLibraryProperties>() {
  override fun getState(): TestLibraryProperties = this

  override fun loadState(state: TestLibraryProperties) {
    data = state.data
  }

  override fun equals(other: Any?): Boolean = (other as? TestLibraryProperties)?.data == data

  override fun hashCode(): Int = data.hashCode()
}