// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.application.readAction
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.findPythonInterpreterForTests
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.fixtures.setPythonInterpreterForTests
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
class PyInspectionInjectionSuppressionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testSuppressedForInjectedIntoNonPythonHostWithoutPythonRuntime() {
    runWithoutPythonSdk {
      withInjectedPythonInto(PsiLanguageInjectionHost::class.java) {
        val file = py.fixture.configureByText(
          "test.json",
          """
            {"code": "x = missing_name"}
          """.trimIndent()
        )
        val injectedElement = findInjectedElement(file)
        timeoutRunBlocking { readAction { assertTrue(NoOpPyInspection().isSuppressedFor(injectedElement)) } }
      }
    }
  }

  @Test
  fun testNotSuppressedForInjectedIntoNonPythonHostWhenPythonRuntimeExists() {
    withInjectedPythonInto(PsiLanguageInjectionHost::class.java) {
      val file = py.fixture.configureByText(
        "test.json",
        """
          {"code": "x = missing_name"}
        """.trimIndent()
      )
      val injectedElement = findInjectedElement(file)
      timeoutRunBlocking { readAction { assertFalse(NoOpPyInspection().isSuppressedFor(injectedElement)) } }
    }
  }

  @Test
  fun testNotSuppressedForInjectedIntoPythonHostWithoutPythonRuntime() {
    runWithoutPythonSdk {
      withInjectedPythonInto(PsiLanguageInjectionHost::class.java) {
        val file = py.fixture.configureByText(
          "test.py",
          "code = \"x = missing_name\""
        )
        val injectedElement = findInjectedElement(file)
        timeoutRunBlocking { readAction { assertFalse(NoOpPyInspection().isSuppressedFor(injectedElement)) } }
      }
    }
  }

  private fun withInjectedPythonInto(hostElementType: Class<out PsiElement>, action: () -> Unit) {
    val injectedLanguageManager = InjectedLanguageManager.getInstance(py.fixture.project)
    injectedLanguageManager.registerMultiHostInjector(createInjector(hostElementType), py.testRootDisposable)
    action()
  }

  private fun createInjector(hostElementType: Class<out PsiElement>): MultiHostInjector {
    return object : MultiHostInjector {
      override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
        val host = context as? PsiLanguageInjectionHost ?: return
        if (!host.isValidHost) return

        registrar.startInjecting(PythonLanguage.INSTANCE)
          .addPlace(null, null, host, ElementManipulators.getValueTextRange(host))
          .doneInjecting()
      }

      override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(hostElementType)
    }
  }

  private fun findInjectedElement(file: PsiFile): PsiElement = timeoutRunBlocking {
    readAction {
      val hosts = PsiTreeUtil.collectElementsOfType(file, PsiLanguageInjectionHost::class.java)
      val host = hosts.firstOrNull { it.text.contains("missing_name") } ?: error("No injection host found in test file")
      val injectedFiles = InjectedLanguageManager.getInstance(py.fixture.project).getInjectedPsiFiles(host)
                          ?: error("No injected PSI files found for host")
      val injectedFile = injectedFiles.first().first as? PsiFile ?: error("Injected PSI root is not a file")
      val targetOffset = injectedFile.text.indexOf("missing_name").takeIf { it >= 0 } ?: 0
      PsiUtilCore.getElementAtOffset(injectedFile, targetOffset)
    }
  }

  private fun runWithoutPythonSdk(action: () -> Unit) {
    val module = py.fixture.module
    val interpreter = findPythonInterpreterForTests(module)
    setPythonInterpreterForTests(module, null)
    try {
      action()
    }
    finally {
      setPythonInterpreterForTests(module, interpreter)
    }
  }

  private class NoOpPyInspection : PyInspection()
}
