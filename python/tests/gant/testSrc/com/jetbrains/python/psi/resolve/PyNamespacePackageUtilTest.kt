// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.IdempotenceChecker
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A directory is a namespace package when it has no `__init__.py`, or when its `__init__.py` declares the package with
 * `pkgutil` or `pkg_resources`.
 */
@TestFor(issues = ["PY-92774"])
@Subsystems.CodeInsight
@Layers.Functional
class PyNamespacePackageUtilTest : PyCodeInsightTestCase() {

  @TestDisposable
  lateinit var testDisposable: Disposable

  @Test
  fun `directory without init file is a namespace package`() {
    myFixture.addFileToProject("pkg/mod.py", "")
    assertTrue(isNamespacePackageAt("pkg"))
  }

  @Test
  fun `init file that extends the path with pkgutil declares a namespace package`() {
    myFixture.addFileToProject("pkg/__init__.py", """
      '''Docstring.'''
      from pkgutil import extend_path
      __path__ = extend_path(__path__, __name__)
      """.trimIndent())
    assertTrue(isNamespacePackageAt("pkg"))
  }

  @Test
  fun `init file with code declares a regular package`() {
    myFixture.addFileToProject("pkg/__init__.py", "x = 1")
    assertFalse(isNamespacePackageAt("pkg"))
  }

  @Test
  fun `edit of the init file changes the answer`() {
    val initFile = myFixture.addFileToProject("pkg/__init__.py", "x = 1")
    assertFalse(isNamespacePackageAt("pkg"))
    runInEdtAndWait {
      WriteCommandAction.runWriteCommandAction(myFixture.project) {
        val document = PsiDocumentManager.getInstance(myFixture.project).getDocument(initFile)!!
        document.setText("__import__('pkg_resources').declare_namespace(__name__)")
        PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
      }
    }
    assertTrue(isNamespacePackageAt("pkg"))
  }

  @Test
  fun `second check of a package reads its init file no more`() {
    myFixture.addFileToProject("pkg/__init__.py", "x = 1")
    // A random idempotence check of the test framework computes a cached value again.
    IdempotenceChecker.disableRandomChecksUntil(testDisposable)
    assertEquals(1L, scans { isNamespacePackageAt("pkg") })
    myFixture.addFileToProject("other.py", "y = 1")
    assertEquals(0L, scans { isNamespacePackageAt("pkg") })
  }

  private fun scans(action: () -> Unit): Long =
    PyCodeInsightCounters.countOnCurrentThread(action).getValue(Counter.NAMESPACE_PACKAGE_SCANS)

  private fun isNamespacePackageAt(path: String): Boolean = runReadActionBlocking {
    val directory: PsiDirectory = myFixture.psiManager.findDirectory(myFixture.findFileInTempDir(path))!!
    isNamespacePackage(directory)
  }
}
