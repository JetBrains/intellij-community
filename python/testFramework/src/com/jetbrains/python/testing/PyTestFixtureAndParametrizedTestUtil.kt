// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection
import com.jetbrains.python.testing.pyTestParametrized.PyTestParametrizedInspection

object PyTestFixtureAndParametrizedTestUtil {
  const val testSubfolder = "/testCompletion"
  fun testInspectionStatic(fixture: CodeInsightTestFixture) {
    fixture.configureByFile("test_for_inspection_test.py")
    fixture.enableInspections(PyUnusedLocalVariableInspection::class.java, PyUnusedParameterInspection::class.java,
                              PyTestParametrizedInspection::class.java)
    fixture.checkHighlighting(true, false, true)
  }
}
