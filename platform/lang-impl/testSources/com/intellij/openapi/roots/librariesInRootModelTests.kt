// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.CustomLibraryTableDescription
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.testFramework.projectModel.library.MockCustomLibraryTableDescription
import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.addLibraryToTable
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.removeLibraryOnDispose
import org.junit.jupiter.api.BeforeEach

@TestApplication
class ProjectLevelLibrariesInRootModelTest : LibrariesFromLibraryTableInRootModelTestCase() {
  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().getLibraryTable(projectFixture.get())

  override fun createLibrary(name: String): Library = projectFixture.get().addProjectLevelLibrary(name)
}

@TestApplication
class ApplicationLevelLibrariesInRootModelTest : LibrariesFromLibraryTableInRootModelTestCase() {
  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().libraryTable

  override fun createLibrary(name: String): Library = projectFixture.get().addApplicationLevelLibrary(name, disposableFixture.get())

  override fun createLibrary(name: String, model: LibraryTable.ModifiableModel): LibraryEx {
    return (model.createLibrary(name) as LibraryEx).also { removeLibraryOnDispose(it, disposableFixture.get()) }
  }
}

@TestApplication
class LibrariesFromCustomTableInRootModelTest : LibrariesFromLibraryTableInRootModelTestCase() {
  @TestDisposable
  lateinit var disposable: Disposable

  override val libraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().getCustomLibraryTableByLevel("mock")!!

  @BeforeEach
  fun registerCustomLibraryTable() {
    ExtensionPointName.create<CustomLibraryTableDescription>("com.intellij.customLibraryTable").point.registerExtension(
      MockCustomLibraryTableDescription(), disposable)
  }

  override fun createLibrary(name: String): Library = projectFixture.get().addLibraryToTable(name, libraryTable).also { removeLibraryOnDispose(it, disposableFixture.get()) }
}