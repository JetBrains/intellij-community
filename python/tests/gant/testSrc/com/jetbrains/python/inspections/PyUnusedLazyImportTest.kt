// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-91604"], classes = [PyUnusedImportsInspection::class])
@Subsystems.Inspections
@Layers.Functional
class PyUnusedLazyImportTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyUnusedImportsInspection::class.java)

  @Test
  fun `unused lazy import is reported as never executed only when nothing else runs its module`() = test("""
    import csv
    #^^^^^^^^^ WARNING Unused import statement 'import csv'
    lazy import json
    #^^^^^^^^^^^^^^^ WARNING Lazy import 'lazy import json' is never used and will never be executed
    lazy import xml.dom as dom
    #^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Lazy import 'lazy import xml.dom as dom' is never used and will never be executed
    lazy from decimal import Decimal, localcontext
    #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Lazy import 'lazy from decimal import Decimal, localcontext' is never used and will never be executed
    lazy import fractions, string
    #           ^^^^^^^^^ WARNING Lazy import 'fractions' is never used and will never be executed
    lazy from bisect import bisect_left, insort
    #                       ^^^^^^^^^^^ WARNING Unused import statement 'bisect_left'

    print(string, insort)
    """.trimIndent())

  @Test
  fun `unused lazy import of a module that is already loaded`() = test("""
    import decimal
    lazy from decimal import Decimal
    #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Unused import statement 'lazy from decimal import Decimal'
    lazy import decimal as dec
    #^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Unused import statement 'lazy import decimal as dec'

    print(decimal)
    """.trimIndent())

  @Test
  fun `quick fix removes lazy from an unused import`() = testQuickFix(
    """
    lazy import json
    """.trimIndent(),
    PyPsiBundle.message("QFIX.remove.lazy.keyword"),
    """
    import json
    """.trimIndent(),
  )

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
  fun `unused lazy import before Python 3 15 gets the plain message`() = test("""
    lazy import json
    #^^^ ERROR Python version 3.14 does not support lazy imports
    #^^^^^^^^^^^^^^^ WARNING Unused import statement 'lazy import json'
    """.trimIndent())
}
