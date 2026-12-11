// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.configurationStore

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.testFramework.configurationStore.copyFilesAndReloadProject
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.loadProjectAndCheckResults
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.div

@TestApplication
class ExternalSystemReloadingTest {
  private val tempDir by tempPathFixture()

  private val testDataRoot
    get() = Path.of(PathManagerEx.getCommunityHomePath()).resolve("platform/external-system-impl/testData/projectReloading")

  @Test
  fun `change iml of imported module`(): Unit = runBlocking {
    loadProjectAndCheckResults(listOf(testDataRoot / "changeIml/initial"), tempDir) { project ->
      val module = ModuleManager.getInstance(project).modules.single()
      assertThat(ModuleRootManager.getInstance(module).orderEntries.filterIsInstance<LibraryOrderEntry>()).isEmpty()
      copyFilesAndReloadProject(project, testDataRoot / "changeIml/update")
      assertThat(ModuleRootManager.getInstance(module).orderEntries.filterIsInstance<LibraryOrderEntry>().single().libraryName).isEqualTo("lib")
    }
  }
}