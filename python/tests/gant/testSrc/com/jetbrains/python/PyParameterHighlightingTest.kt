// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.validation.PyParameterHighlightingAnnotator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
@TestFor(issues = ["PY-94504"], classes = [PyParameterHighlightingAnnotator::class])
class PyParameterHighlightingTest : PyCodeInsightTestCase() {
  @Test // junit5-skill
  @TestCaseOptions(enableInfos = true, inDumbMode = true)
  fun `parameters and the references to them are highlighted in dumb mode`() = test("""
    class C:
    #     └ INFORMATION PY.CLASS_DEFINITION
        def method(self, x, *args, **kwargs):
    #       │      │     │  │      ^^^^^^^^ INFORMATION PY.PARAMETER
    #       │      │     │  ^^^^^ INFORMATION PY.PARAMETER
    #       │      │     └ INFORMATION PY.PARAMETER
    #       │      ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^ INFORMATION PY.FUNC_DEFINITION
            self.x = x
    #       │        └ INFORMATION PY.PARAMETER
    #       ^^^^ INFORMATION PY.SELF_PARAMETER
            def nested():
    #           ^^^^^^ INFORMATION PY.NESTED_FUNC_DEFINITION
                return self.x, args, kwargs
    #                  │       │     ^^^^^^ INFORMATION PY.PARAMETER
    #                  │       ^^^^ INFORMATION PY.PARAMETER
    #                  ^^^^ INFORMATION PY.SELF_PARAMETER

        @classmethod
    #   │^^^^^^^^^^^ INFORMATION PY.DECORATOR
    #   └ INFORMATION PY.DECORATOR
        def create(cls):
    #       │      ^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^ INFORMATION PY.FUNC_DEFINITION
            return cls()
    #              ^^^ INFORMATION PY.SELF_PARAMETER

        @staticmethod
    #   │^^^^^^^^^^^^ INFORMATION PY.DECORATOR
    #   └ INFORMATION PY.DECORATOR
        def helper(first):
    #       │      ^^^^^ INFORMATION PY.PARAMETER
    #       ^^^^^^ INFORMATION PY.FUNC_DEFINITION
            return first.self
    #              ^^^^^ INFORMATION PY.PARAMETER

        def renamed(this):
    #       │       ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^^ INFORMATION PY.FUNC_DEFINITION
            return this
    #              ^^^^ INFORMATION PY.SELF_PARAMETER


    def function(self):
    #   │        ^^^^ INFORMATION PY.PARAMETER
    #   ^^^^^^^^ INFORMATION PY.FUNC_DEFINITION
        return self
    #          ^^^^ INFORMATION PY.PARAMETER
    """)

  @Test // junit5-skill
  fun `the dumb mode highlighting does not ask the stub-based function for its modifier`(@TestDisposable disposable: Disposable) {
    myFixture.configureByText("a.py", """
      class C:
          def method(self):
              return self
    """.trimIndent())
    PyCodeInsightCounters.enable(disposable)
    val beforeDumbMode = PyCodeInsightCounters.snapshot()
    doHighlightingInDumbMode()
    val afterDumbMode = PyCodeInsightCounters.snapshot()
    myFixture.doHighlighting()
    val afterSmartMode = PyCodeInsightCounters.snapshot()

    assertEquals(0, (afterDumbMode - beforeDumbMode)[Counter.FUNCTION_MODIFIER_SIBLING_VISITS])
    // The smart mode asks, so the counter can see the request.
    assertThat((afterSmartMode - afterDumbMode)[Counter.FUNCTION_MODIFIER_SIBLING_VISITS]).isPositive()
  }

  @Test // junit5-skill
  @TestFor(issues = ["PY-94505"])
  @TestCaseOptions(enableInfos = true, inDumbMode = true)
  fun `keyword arguments are highlighted in dumb mode`() = test("""
    def function(first, second=None): ...
    #   │        │      ^^^^^^ INFORMATION PY.PARAMETER
    #   │        ^^^^^ INFORMATION PY.PARAMETER
    #   ^^^^^^^^ INFORMATION PY.FUNC_DEFINITION


    class Base:
    #     ^^^^ INFORMATION PY.CLASS_DEFINITION
        def method(self, flag):
    #       │      │     ^^^^ INFORMATION PY.PARAMETER
    #       │      ^^^^ INFORMATION PY.SELF_PARAMETER
    #       ^^^^^^ INFORMATION PY.FUNC_DEFINITION
            function(first=flag, second=self)
    #                │     │     │      ^^^^ INFORMATION PY.SELF_PARAMETER
    #                │     │     ^^^^^^ INFORMATION PY.KEYWORD_ARGUMENT
    #                │     ^^^^ INFORMATION PY.PARAMETER
    #                ^^^^^ INFORMATION PY.KEYWORD_ARGUMENT
            self.method(flag=flag)
    #       │           │    ^^^^ INFORMATION PY.PARAMETER
    #       │           ^^^^ INFORMATION PY.KEYWORD_ARGUMENT
    #       ^^^^ INFORMATION PY.SELF_PARAMETER


    class Derived(Base, metaclass=type): ...
    #     │             ^^^^^^^^^ INFORMATION PY.KEYWORD_ARGUMENT
    #     ^^^^^^^ INFORMATION PY.CLASS_DEFINITION


    function(1, second=2)
    #           ^^^^^^ INFORMATION PY.KEYWORD_ARGUMENT
    function(*[1], **{"second": 2})
    """)
}
