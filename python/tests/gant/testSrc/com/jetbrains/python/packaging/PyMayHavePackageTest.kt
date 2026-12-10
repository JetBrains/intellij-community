// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.TestPythonPackageManager
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.resolve.PackageAvailabilityService
import com.jetbrains.python.psi.resolve.PackageAvailabilitySpec
import com.jetbrains.python.psi.resolve.mayHavePackage
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [PackageAvailabilityService.mayHavePackage] tells whether the environment of a file may have a package. */
@Subsystems.Packaging
@Layers.Functional
@TestFor(issues = ["PY-94431"], classes = [PackageAvailabilityService::class])
class PyMayHavePackageTest : PyCodeInsightTestCase() {
  private val sqlAlchemy = PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy")

  @Test
  fun `a file does not have a package that no root holds`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertFalse(mayHave(file, sqlAlchemy))
  }

  @Test
  fun `a file may have a package in the project`() {
    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy/__init__.py", "") }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertTrue(mayHave(file, sqlAlchemy))
  }

  @Test
  fun `a stub of the package is enough`() {
    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy.pyi", "") }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertTrue(mayHave(file, sqlAlchemy))
  }

  @Test
  fun `any name of the spec is enough`() {
    runInEdtAndWait { myFixture.addFileToProject("flask_sqlalchemy/__init__.py", "") }
    val file = myFixture.configureByText("models.py", "import flask_sqlalchemy")

    assertTrue(mayHave(file, PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy", "flask_sqlalchemy")))
  }

  @Test
  fun `a new package in the project changes the answer`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")
    assertFalse(mayHave(file, sqlAlchemy))

    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy/__init__.py", "") }

    assertTrue(mayHave(file, sqlAlchemy))
  }

  @Test
  fun `a package that the package manager adds after the first answer changes the answer`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")
    assertFalse(mayHave(file, sqlAlchemy))
    val manager = packageManagerOf(file)
    val packages = manager.listInstalledPackagesSnapshot()

    try {
      runBlocking { manager.installPackages(packages + PythonPackage("SQLAlchemy", "2.0.0", false)) }

      assertTrue(mayHave(file, sqlAlchemy))
    }
    finally {
      runBlocking { manager.installPackages(packages) }
    }
  }

  @Test
  fun `a file without an interpreter may have each package`() {
    val file = runReadActionBlocking {
      PsiFileFactory.getInstance(myFixture.project).createFileFromText("models.py", PythonLanguage.getInstance(), "import sqlalchemy")
    }
    assertNull(runReadActionBlocking { PyBuiltinCache.findInterpreterForFile(file) })

    assertTrue(mayHave(file, sqlAlchemy))
  }

  @Test
  fun `a member name of the spec is enough`() {
    runInEdtAndWait {
      myFixture.addFileToProject("sqlalchemy/__init__.py", "from .orm import Session")
      myFixture.addFileToProject("sqlalchemy/orm.py", "class Session: ...")
    }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertTrue(mayHave(file, PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy.Session")))
  }

  @Test
  fun `the code fragments of a file share the answer of the file`() {
    val file = myFixture.configureByText("models.py", "x = 1")
    val anchor = runReadActionBlocking { PsiTreeUtil.findChildOfType(file, PyTargetExpression::class.java)!! }

    val counts = PyCodeInsightCounters.countOnCurrentThread {
      repeat(FRAGMENTS) {
        val fragmentElement = runReadActionBlocking { PyUtil.createExpressionFromFragment("sqlalchemy.Column", anchor)!! }
        assertFalse(mayHave(fragmentElement, sqlAlchemy))
      }
    }

    assertEquals(1L, counts.getValue(Counter.MAY_HAVE_PACKAGE_COMPUTATIONS))
  }

  private fun mayHave(anchor: PsiElement, spec: PackageAvailabilitySpec): Boolean = runReadActionBlocking { mayHavePackage(anchor, spec) }

  private fun packageManagerOf(file: PsiFile): TestPythonPackageManager {
    val interpreter = checkNotNull(runReadActionBlocking { PyBuiltinCache.findInterpreterForFile(file) }) { "No interpreter of the file" }
    return PythonPackageManager.forPythonInterpreter(interpreter) as TestPythonPackageManager
  }

  private companion object {
    const val FRAGMENTS = 5
  }
}
