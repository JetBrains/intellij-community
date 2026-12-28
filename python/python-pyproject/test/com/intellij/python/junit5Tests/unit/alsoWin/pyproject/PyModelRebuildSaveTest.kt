// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.configurationStore.saveSettings
import com.intellij.idea.TestFor
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.internal.platformBridge.rebuildPyProjectModelForTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.io.write
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * A rebuild of the model saves the project only when it changed the model. An unsaved module of another writer, such as
 * the wizard of a new module, shows the save: its `.iml` is on the disk only after one.
 */
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
@TestFor(issues = ["PY-95200"])
internal class PyModelRebuildSaveTest {
  private val pathFixture = tempPathFixture()
  private val projectFixture = projectFixture(pathFixture)

  @Test
  fun `a rebuild without a pyproject toml does not save the module of another writer`(): Unit = timeoutRunBlocking {
    val iml = addUnsavedModule()

    rebuildPyProjectModelForTest(projectFixture.get())

    assertThat(iml).describedAs("the rebuild changed nothing, so it saves nothing").doesNotExist()
    saveSettings(projectFixture.get())
    assertThat(iml).describedAs("the module was there to save").exists()
  }

  @Test
  fun `a rebuild that changes the model saves the project`(): Unit = timeoutRunBlocking {
    val iml = addUnsavedModule()
    pathFixture.get().resolve("member").resolve(PY_PROJECT_TOML).write("[project]\nname = \"member\"")

    rebuildPyProjectModelForTest(projectFixture.get())

    assertThat(iml).describedAs("the rebuild added a module, so it saves the project").exists()
  }

  /** Adds a module without a content root, and returns the path of its `.iml`, which is not on the disk yet. */
  private suspend fun addUnsavedModule(): Path {
    val iml = pathFixture.get().resolve("other.iml")
    edtWriteAction { ModuleManager.getInstance(projectFixture.get()).newModule(iml, PYTHON_MODULE_ID) }
    assertThat(iml).doesNotExist()
    return iml
  }
}
