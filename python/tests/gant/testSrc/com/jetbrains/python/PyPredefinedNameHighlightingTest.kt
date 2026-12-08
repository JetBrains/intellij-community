// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.validation.PyDefinitionsHighlightingAnnotator
import org.junit.jupiter.api.Test

@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
@TestFor(issues = ["PY-94506"], classes = [PyDefinitionsHighlightingAnnotator::class])
class PyPredefinedNameHighlightingTest : PyCodeInsightTestCase() {
  @Test // junit5-skill
  @TestCaseOptions(enableInfos = true, inDumbMode = true)
  fun `predefined names are highlighted in dumb mode`() = test("""
    class Actions:
    #     ^^^^^^^ INFORMATION PY.CLASS_DEFINITION
        __slots__ = ()
    #   ^^^^^^^^^ INFORMATION PY.PREDEFINED_USAGE
        __made_up__ = ()

        def __new__(cls):
    #       │       ^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^^ INFORMATION PY.PREDEFINED_DEFINITION
            super.__init__(cls)
    #             │        ^^^ INFORMATION PY.SELF_PARAMETER
    #             ^^^^^^^^ INFORMATION PY.PREDEFINED_USAGE
            return super().__new__(cls)
    #                      │       ^^^ INFORMATION PY.SELF_PARAMETER
    #                      ^^^^^^^ INFORMATION PY.PREDEFINED_USAGE

        def __init__(self):
    #       │        ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^^^ INFORMATION PY.PREDEFINED_DEFINITION
            self.keys = self.__class__.__dict__.keys()
    #       │           │    │         ^^^^^^^^ INFORMATION PY.PREDEFINED_USAGE
    #       │           │    ^^^^^^^^^ INFORMATION PY.PREDEFINED_USAGE
    #       │           ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^ INFORMATION PY.SELF_PARAMETER
            self.__made_up__ = self.__made_up__
    #       │                  ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^ INFORMATION PY.SELF_PARAMETER


    __doc__ = __name__
    """)
}
