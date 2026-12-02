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
class RequirementsCompletionTest {
  private val py by pyDependencyFixture("completion")

  @Test
  fun testPackageNameCompletion(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("mypy", "mypy-extensions"))

    py.completeInRequirementsFile()
    py.checkCompletionResults("mypy", "mypy-extensions")
  }

  // PY-72776: a hyphenated repository name matches the user's underscore prefix.
  @Test
  fun testPackageNameCompletionUnderscoreMatchesHyphen(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("factory-boy", "factory-bot"))

    py.completeInRequirementsFile()
    // The user typed `factory_`, so suggestions preserve the underscore style.
    py.checkCompletionResults("factory_boy", "factory_bot")
  }

  // The hyphen/underscore collapse must leave dotted names alone — `zope.interface` is a legit pip name,
  // whereas `zope-interface` is not and would make pip fail to install.
  @Test
  fun testPackageNameCompletionPreservesDots(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("zope.interface", "zope.event"))

    py.completeInRequirementsFile()
    py.checkCompletionResults("zope.interface", "zope.event")
  }


  @Test
  fun testPackageNameInProjectTablePyProjectToml(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("mypy", "mypy-extensions"))

    py.completeInTomlFile()
    py.checkCompletionResults("mypy", "mypy-extensions")
  }

  @Test
  fun testPackageNameInBuildSystemTablePyProjectToml(): Unit = timeoutRunBlocking {
    py.mockPackageNames(listOf("mypy", "mypy-extensions"))

    py.completeInTomlFile()
    py.checkCompletionResults("mypy", "mypy-extensions")
  }

  @Test
  fun testVersionCompletion(): Unit = timeoutRunBlocking {
    py.mockPackageDetails("mypy", listOf("1.7.0", "1.6.1", "1.6.0"))

    py.completeInRequirementsFile()
    py.checkCompletionResultsOrdered("1.7.0", "1.6.1", "1.6.0")
  }

  @Test
  fun testVersionInBuildSystemTablePyProjectToml(): Unit = timeoutRunBlocking {
    py.mockPackageDetails("mypy", listOf("1.7.0", "1.6.1", "1.6.0"))

    py.completeInTomlFile()
    py.checkCompletionResultsOrdered("1.7.0", "1.6.1", "1.6.0")
  }

  @Test
  fun testVersionInProjectTablePyProjectToml(): Unit = timeoutRunBlocking {
    py.mockPackageDetails("mypy", listOf("1.7.0", "1.6.1", "1.6.0"))

    py.completeInTomlFile()
    py.checkCompletionResultsOrdered("1.7.0", "1.6.1", "1.6.0")
  }
}