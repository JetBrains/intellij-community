// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.regexp

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.junit.jupiter.api.Test

@Layers.Functional
@Subsystems.CodeInsight
@TestFor(classes = [PythonRegexpInjector::class])
class PyRegexpInjectionTest : PyCodeInsightTestCase() {
  @Test
  fun `the positional pattern of a re function is a regexp`() = test("""
    import re

    re.compile(r"a)")
    #             └ ERROR Unmatched closing ')'
    re.sub(r"a)", "(", "b")
    #         └ ERROR Unmatched closing ')'
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-81301"])
  fun `the keyword pattern of a re function is a regexp`() = test("""
    import re

    re.compile(pattern=r"a)")
    #                     └ ERROR Unmatched closing ')'
    re.sub(repl="(", pattern=r"a)", string="b")
    #                           └ ERROR Unmatched closing ')'
    re.compile(pattern=r"a) # (", flags=re.X)
    #                     └ ERROR Unmatched closing ')'
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-81301"])
  fun `only the pattern of a re function is a regexp`() = test("""
    import re

    re.sub(r"a", repl="(", string=")")
    re.match(r"a", string="(")
    re.escape(pattern="(")
    """.trimIndent())
}
