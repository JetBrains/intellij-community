// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.CustomLibraryTableDescription
import com.intellij.openapi.roots.libraries.LibraryTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.testFramework.projectModel.library.MockCustomLibraryTableDescription
import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.addLibraryToTable
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.removeLibraryOnDispose
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ProjectLibraryTableTest : LibraryTableTestCase() {
  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().getLibraryTable(projectFixture.get())

  override fun createLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit): LibraryEx {
    return projectFixture.get().addProjectLevelLibrary(name, setup)
  }

  @Test
  fun `do not add library with existing name`() {
    val a = createLibrary("a")
    val model1 = libraryTable.modifiableModel
    val b = createLibrary("b", model1)
    val model2 = libraryTable.modifiableModel
    createLibrary("b", model2)
    runWriteActionAndWait {
      model1.commit()
      model2.commit()
    }
    Assertions.assertThat(libraryTable.libraries).containsExactlyInAnyOrder(a, b)
  }
}

@TestApplication
class ApplicationLibraryTableTest : LibraryTableTestCase() {
  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().libraryTable

  override fun createLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit): LibraryEx {
    return projectFixture.get().addApplicationLevelLibrary(name, disposableFixture.get(), setup)
  }

  override fun createLibrary(name: String, model: LibraryTable.ModifiableModel): LibraryEx {
    return (model.createLibrary(name) as LibraryEx).also { removeLibraryOnDispose(it, disposableFixture.get()) }
  }
}

@TestApplication
class CustomLibraryTableTest : LibraryTableTestCase() {
  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().getCustomLibraryTableByLevel("mock")!!

  @BeforeEach
  fun registerCustomLibraryTable() {
    ExtensionPointName.create<CustomLibraryTableDescription>("com.intellij.customLibraryTable").point.registerExtension(
      MockCustomLibraryTableDescription(), disposable)
  }

  override fun createLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit): LibraryEx {
    return projectFixture.get().addLibraryToTable(name, libraryTable).also { removeLibraryOnDispose(it, disposableFixture.get()) }
  }
}
