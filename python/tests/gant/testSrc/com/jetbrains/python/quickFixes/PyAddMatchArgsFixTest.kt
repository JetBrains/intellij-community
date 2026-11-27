// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyPatternInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyAddMatchArgsFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyAddMatchArgsFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  @Test
  fun testAddMatchArgsBasic() {
    quickFix.doQuickFixTest(PyPatternInspection::class.java, PyPsiBundle.message("QFIX.add.match.args.to.class", "Point"))
  }

  @Test
  fun testAddMatchArgsFilterAttributes() {
    quickFix.doQuickFixTest(PyPatternInspection::class.java, PyPsiBundle.message("QFIX.add.match.args.to.class", "C"))
  }

  @Test
  fun testAddMatchArgsNoInit() {
    quickFix.doQuickFixTest(PyPatternInspection::class.java, PyPsiBundle.message("QFIX.add.match.args.to.class", "Empty"))
  }

  @Test
  fun testAddMatchArgsOnlySelf() {
    quickFix.doQuickFixTest(PyPatternInspection::class.java, PyPsiBundle.message("QFIX.add.match.args.to.class", "OnlySelf"))
  }
}
