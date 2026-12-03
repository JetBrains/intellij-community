// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pixi.backend.add

import com.intellij.idea.TestFor
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.PyBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.run.PythonInterpreterTargetEnvironmentFactory
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.collectAddInterpreterActions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The "Custom" section of the interpreter widget, the "Custom environment" link of the banner and the "Add Interpreter"
 * menu of the settings list where to add an interpreter. Pixi is an environment type of the local machine, so the Pixi
 * plugin adds no row to them.
 */
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
@TestFor(issues = ["PY-94714"])
internal class PixiAddInterpreterActionsTest {
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture()

  @Test
  fun `each add interpreter action names a target`() {
    val actions = collectAddInterpreterActions(ModuleOrProject.ModuleAndProject(pyProjectFixture.get())) { }
    val local = PyBundle.message("sdk.create.targets.local")
    val targets = PythonInterpreterTargetEnvironmentFactory.EP_NAME.extensionList.map { it.getTargetType().displayName }

    assertThat(actions.map { it.target })
      .describedAs("the targets of the add interpreter actions")
      .containsOnlyOnce(local)
      .allSatisfy { assertThat(it).isIn(targets + local) }
  }
}
