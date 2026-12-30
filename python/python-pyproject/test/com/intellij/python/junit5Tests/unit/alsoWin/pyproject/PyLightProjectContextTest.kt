// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsVault
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.python.pyproject.model.internal.host.PY_LIGHT_HOST_KEY
import com.intellij.python.pyproject.model.internal.platformBridge.rebuildPyProjectModelForTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.io.write
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKeyAppLevel(key = PY_LIGHT_HOST_KEY, value = "true")
@Subsystems.IDE
@Layers.Functional
internal class PyLightProjectContextTest {
  private val root = tempPathFixture()
  private val outside = tempPathFixture()
  private val fixture = projectFixture(root, openAfterCreation = true)

  @Test
  fun `the action context selects the owner of a file without a module`(): Unit = timeoutRunBlocking {
    val project = fixture.get()
    val child = root.get().resolve("child")
    child.resolve(PY_PROJECT_TOML).write("[project]\nname = 'child'")
    val script = child.resolve("main.py").apply { write("") }
    SettingsVault.getInstance().reload(SettingsContext.project(project))
    rebuildPyProjectModelForTest(project)
    assertThat(ModuleManager.getInstance(project).modules).isEmpty()

    for (path in listOf(child, script, outside.get())) {
      val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
      val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
        sink[CommonDataKeys.PROJECT] = project
        sink[CommonDataKeys.VIRTUAL_FILE] = file
      }
      val owner = readAction { context.getData(PyProjectDataKeys.PY_PROJECT) }
      assertThat(owner?.baseDir).isEqualTo(if (path == outside.get()) null else child)
    }
  }
}
