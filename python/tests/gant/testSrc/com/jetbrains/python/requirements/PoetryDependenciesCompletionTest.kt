// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.requirements

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyDependencyFixture
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.PackagingRequirements
@Components.Completion
@Layers.Functional
class PoetryDependenciesCompletionTest {
  private val py by pyDependencyFixture("poetry")

  @Test
  fun testPackageNameCompletion(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("mypy", "mypy-extensions"))

    py.completeInTomlFile()
    py.checkCompletionResults("mypy", "mypy-extensions")
  }

  @Test
  fun testVersionCompletion(): Unit = timeoutRunBlocking {
    py.mockPackageDetails("mypy-extensions", listOf("1.0.0", "0.4.4"))

    py.completeInTomlFile()
    py.checkCompletionResultsOrdered("\"1.0.0\"", "\"0.4.4\"")
  }
}
