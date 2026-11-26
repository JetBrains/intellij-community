// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import org.junit.jupiter.api.Test

@Subsystems.Inspections
@Layers.Functional
@TestFor(classes = [PyFromFutureImportInspection::class])
@PyCodeInsightTestCase.TestInspections(enableInspections = [PyFromFutureImportInspection::class])
class PyFromFutureImportInspectionTest : PyCodeInsightTestCase() {
  @Test
  fun `future import after another import`() = test("""
    import os
    from __future__ import annotations
    #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING from '__future__' imports must occur at the beginning of the file
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-25942"])
  fun `import from a module named __future__ in a package is not a future import`() = test("""
    import os
    from pkg.__future__ import feature
    from . import __future__
    from .__future__ import feature
    """.trimIndent(),
    "pkg/__init__.py" to "",
    "pkg/__future__.py" to "feature = 1",
    "__init__.py" to "",
    "__future__.py" to "feature = 1",
  )

  @Test
  @TestFor(issues = ["PY-25942"])
  fun `future import after an import from a module named __future__ in a package`() = test("""
    from pkg.__future__ import feature
    from __future__ import annotations
    #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING from '__future__' imports must occur at the beginning of the file
    """.trimIndent(),
    "pkg/__init__.py" to "",
    "pkg/__future__.py" to "feature = 1",
  )

  @Test
  @TestFor(issues = ["PY-25942"])
  // The module `__future__.py` of the project hides the module of the standard library.
  @PyCodeInsightTestCase.TestInspections(
    enableInspections = [PyFromFutureImportInspection::class],
    disableInspections = [PyUnresolvedReferencesInspection::class],
  )
  fun `future import after a relative import from a module named __future__`() = test("""
    from .__future__ import feature
    from __future__ import annotations
    #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING from '__future__' imports must occur at the beginning of the file
    """.trimIndent(),
    "__init__.py" to "",
    "__future__.py" to "feature = 1",
  )
}
