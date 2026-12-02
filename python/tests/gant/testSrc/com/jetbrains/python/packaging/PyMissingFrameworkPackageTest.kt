// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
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
import com.jetbrains.python.psi.resolve.isPackageKnownMissing
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [PackageAvailabilityService.isPackageKnownMissing] tells whether the environment of a file does not have a package. */
@Subsystems.Packaging
@Layers.Functional
@TestFor(issues = ["PY-94431"], classes = [PackageAvailabilityService::class])
class PyMissingFrameworkPackageTest : PyCodeInsightTestCase() {
  private val sqlAlchemy = PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy")

  @Test
  fun `a package that no root holds is missing`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertTrue(isMissing(file, sqlAlchemy))
  }

  @Test
  fun `a package in the project is not missing`() {
    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy/__init__.py", "") }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertFalse(isMissing(file, sqlAlchemy))
  }

  @Test
  fun `a stub of the package is enough`() {
    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy.pyi", "") }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertFalse(isMissing(file, sqlAlchemy))
  }

  @Test
  fun `any name of the spec is enough`() {
    runInEdtAndWait { myFixture.addFileToProject("flask_sqlalchemy/__init__.py", "") }
    val file = myFixture.configureByText("models.py", "import flask_sqlalchemy")

    assertFalse(isMissing(file, PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy", "flask_sqlalchemy")))
  }

  @Test
  fun `a new package in the project changes the answer`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")
    assertTrue(isMissing(file, sqlAlchemy))

    runInEdtAndWait { myFixture.addFileToProject("sqlalchemy/__init__.py", "") }

    assertFalse(isMissing(file, sqlAlchemy))
  }

  @Test
  fun `a package that the package manager lists is not missing`() {
    val file = myFixture.configureByText("models.py", "import sqlalchemy")
    assertTrue(isMissing(file, sqlAlchemy))
    val manager = packageManagerOf(file)
    val packages = manager.listInstalledPackagesSnapshot()

    try {
      runBlocking { manager.installPackages(packages + PythonPackage("SQLAlchemy", "2.0.0", false)) }

      assertFalse(isMissing(file, sqlAlchemy))
    }
    finally {
      runBlocking { manager.installPackages(packages) }
    }
  }

  @Test
  fun `a file without an interpreter does not miss a package`() {
    val file = runReadActionBlocking {
      PsiFileFactory.getInstance(myFixture.project).createFileFromText("models.py", PythonLanguage.getInstance(), "import sqlalchemy")
    }
    assertNull(runReadActionBlocking { PyBuiltinCache.findInterpreterForFile(file) })

    assertFalse(isMissing(file, sqlAlchemy))
  }

  @Test
  fun `a member name of the spec is enough`() {
    runInEdtAndWait {
      myFixture.addFileToProject("sqlalchemy/__init__.py", "from .orm import Session")
      myFixture.addFileToProject("sqlalchemy/orm.py", "class Session: ...")
    }
    val file = myFixture.configureByText("models.py", "import sqlalchemy")

    assertFalse(isMissing(file, PackageAvailabilitySpec("SQLAlchemy", "sqlalchemy.Session")))
  }

  @Test
  fun `the code fragments of a file share the answer of the file`() {
    val file = myFixture.configureByText("models.py", "x = 1")
    val anchor = runReadActionBlocking { PsiTreeUtil.findChildOfType(file, PyTargetExpression::class.java)!! }

    val counts = PyCodeInsightCounters.countOnCurrentThread {
      repeat(FRAGMENTS) {
        val fragmentElement = runReadActionBlocking { PyUtil.createExpressionFromFragment("sqlalchemy.Column", anchor)!! }
        assertTrue(isMissing(fragmentElement.containingFile, sqlAlchemy))
      }
    }

    assertEquals(1L, counts.getValue(Counter.PACKAGE_MISSING_COMPUTATIONS))
  }

  private fun isMissing(file: PsiFile, spec: PackageAvailabilitySpec): Boolean = runReadActionBlocking { isPackageKnownMissing(file, spec) }

  private fun packageManagerOf(file: PsiFile): TestPythonPackageManager {
    val interpreter = checkNotNull(runReadActionBlocking { PyBuiltinCache.findInterpreterForFile(file) }) { "No interpreter of the file" }
    return PythonPackageManager.forPythonInterpreter(interpreter) as TestPythonPackageManager
  }

  private companion object {
    const val FRAGMENTS = 5
  }
}
