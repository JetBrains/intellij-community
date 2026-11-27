// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 *  tests for the `regex` package
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
class PyRegexTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun `test avoid class failing because there are no tests`() {
    // TODO: delete this when we refactor to JUnit5
  }

  private fun doTestInjectedText(text: String, expected: String): PsiElement {
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    val languageManager = InjectedLanguageManager.getInstance(py.fixture.project)
    val host = runReadActionBlocking { languageManager.getInjectionHost(py.getElementAtCaret()) }
    assertNotNull(host)
    val files = runReadActionBlocking { languageManager.getInjectedPsiFiles(host!!) }
    assertNotNull(files)
    assertFalse(files!!.isEmpty())
    val injected = files[0]!!.first
    runReadActionBlocking { assertEquals(expected, injected.text) }
    return injected
  }

  @ParameterizedTest
  @ValueSource(strings = ["compile", "splititer", "subf", "subfn", "template"])
  @TestFor(issues = ["PY-21499"])
  fun `language injection`(regexFunction: String) {
    py.runWithAdditionalFileInLibDir("regex/__init__.py", "from ._main import $regexFunction") {
      py.runWithAdditionalFileInLibDir("regex/_main.py", "def $regexFunction(): ...") {
        doTestInjectedText(
          """
        import regex
       
        regex.$regexFunction("<caret>.*a")
        """.trimIndent(),
          ".*a"
        )
      }
    }
  }
}
