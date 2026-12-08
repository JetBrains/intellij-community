// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.types.PyModuleType
import org.junit.jupiter.api.Test

/**
 * A submodule that an import in the file binds is an attribute of its package.
 */
@TestFor(classes = [PyModuleType::class])
@Subsystems.Inspections
@Layers.Functional
class PyImportedSubmoduleReferenceTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyUnresolvedReferencesInspection::class.java)

  @Test
  @TestFor(issues = ["PY-94724"])
  fun `imported submodule binds only its own name in the package`() = test("""
    import pkg.child

    pkg.child.f()
    pkg.xchild.f() # WARNING Cannot find reference 'xchild' in 'pkg'
    """.trimIndent(), "pkg/__init__.py" to "", "pkg/child.py" to """
    def f(): ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94723"])
  fun `from import of a submodule with an alias binds the submodule name in the package`() = test("""
    import pkg
    from pkg import sub as my_sub

    pkg.sub.f()
    pkg.my_sub.f() # WARNING Cannot find reference 'my_sub' in 'pkg'
    """.trimIndent(), "pkg/__init__.py" to "", "pkg/sub.py" to """
    def f(): ...
    """.trimIndent())
}
