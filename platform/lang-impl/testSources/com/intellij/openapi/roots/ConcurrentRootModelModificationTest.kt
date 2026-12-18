// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots

import com.intellij.openapi.module.Module
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ConcurrentRootModelModificationTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  lateinit var module: Module

  @BeforeEach
  fun setUp() {
    module = projectFixture.get().createModule()
  }

  @Test
  fun `commit one model and dispose another`() {
    val foo = projectFixture.get().addProjectLevelLibrary("foo")
    val bar = projectFixture.get().addProjectLevelLibrary("bar")
    val model1 = createModifiableModel(module)
    val model2 = createModifiableModel(module)
    model1.addLibraryEntry(foo)
    model2.addLibraryEntry(bar)
    commitModifiableRootModel(model1)
    model2.dispose()
    val libraryEntry = dropModuleSourceEntry(ModuleRootManager.getInstance(module), 1).single() as LibraryOrderEntry
    assertThat(libraryEntry.library).isEqualTo(foo)
  }

  @Test
  fun `last committed model wins`() {
    val foo = projectFixture.get().addProjectLevelLibrary("foo")
    val bar = projectFixture.get().addProjectLevelLibrary("bar")
    val model1 = createModifiableModel(module)
    model1.addLibraryEntry(foo)
    val model2 = createModifiableModel(module)
    model2.addLibraryEntry(bar)
    commitModifiableRootModel(model1)
    commitModifiableRootModel(model2)
    val libraryEntry = dropModuleSourceEntry(ModuleRootManager.getInstance(module), 1).single() as LibraryOrderEntry
    assertThat(libraryEntry.library).isEqualTo(bar)
  }
}