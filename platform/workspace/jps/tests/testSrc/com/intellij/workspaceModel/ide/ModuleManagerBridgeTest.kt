// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.workspaceModel.ide

import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.removeModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class ModuleManagerBridgeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  @Test
  fun `remove module with module library`() {
    val module = project.createModule()
    module.addModuleLevelLibrary("foo")
    assertThat(storage.entities(ModuleEntity::class.java).toList()).hasSize(1)
    assertThat(storage.entities(LibraryEntity::class.java).toList()).hasSize(1)
    project.removeModule(module)
    assertThat(storage.entities(ModuleEntity::class.java).toList()).isEmpty()
    assertThat(storage.entities(LibraryEntity::class.java).toList()).isEmpty()
  }

  private val storage
    get() = WorkspaceModel.getInstance(project).currentSnapshot
}