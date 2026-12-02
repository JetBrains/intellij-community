// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyArgumentListInspection
import org.junit.jupiter.api.Test

/**
 * A call of a function with `@patch` decorators passes no arguments for the mocks that the decorators inject.
 *
 * The mocks follow the positional arguments of the call, so the function accepts any arguments, as typeshed types it.
 */
@TestFor(issues = ["PY-94680"])
@Subsystems.CodeInsight
@Components.Unittest
@Layers.Functional
class PyMockPatchedFunctionCallTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyArgumentListInspection::class.java)

  @Test
  fun `call passes no argument for the mock of patch object`() = test("""
    from unittest import mock

    class Host:
        def check(self) -> None: ...

    @mock.patch.object(Host, "check")
    def helper(arg: int, mock_check) -> str: ...

    helper(1)
    # └ TYPE (...) -> str
    helper(mock_check=None, arg=1)
    helper.__name__
    #      └ TYPE str
    """.trimIndent())

  @Test
  fun `call passes no arguments for the mocks of stacked patch decorators`() = test("""
    from unittest.mock import patch

    @patch("os.getcwd")
    @patch("os.listdir")
    def helper(arg, flag, listdir_mock, getcwd_mock): ...

    helper(1, True)
    """.trimIndent())

  @Test
  fun `method call passes no argument for the mock`() = test("""
    import unittest
    from unittest import mock

    class Host:
        def check(self) -> None: ...

    class T(unittest.TestCase):
        def test_it(self):
            self.helper(1)

        @mock.patch.object(Host, "check")
        def helper(self, arg, mock_check): ...
    """.trimIndent())

  @Test
  fun `class patch applies to test methods only`() = test("""
    import unittest
    from unittest.mock import patch

    @patch("os.getcwd")
    class T(unittest.TestCase):
        def test_it(self, getcwd_mock): ...

        def helper(self, arg): ...

        def run_all(self):
            self.test_it()
            self.helper() # WARNING Parameter 'arg' unfilled
    """.trimIndent())

  @Test
  fun `constructor call passes no argument for the mock of the initializer`() = test("""
    from unittest.mock import patch

    class C:
        @patch("os.getcwd")
        def __init__(self, getcwd_mock): ...

    C()
    """.trimIndent())

  @Test
  fun `parameter with a default value gets no mock`() = test("""
    from unittest.mock import patch

    @patch("os.getcwd")
    def helper(arg, getcwd_mock, strict=False): ...

    helper(1)
    helper(1, strict=True)
    """.trimIndent())

  @Test
  fun `decorator with a new argument injects no mock`() = test("""
    from unittest.mock import patch

    @patch("os.getcwd", new=lambda: "/tmp")
    def helper(arg): ...

    helper(1)
    helper() # WARNING Parameter 'arg' unfilled
    """.trimIndent())

  @Test
  fun `awaited call of an async function keeps the result type`() = test("""
    from unittest.mock import patch

    @patch("os.getcwd")
    async def helper(arg, getcwd_mock) -> int: ...

    async def main():
        result = await helper(1)
    #   └ TYPE int
    """.trimIndent())

  @Test
  fun `decorator named patch from another module keeps the parameters`() = test("""
    from lib import helper

    helper() # WARNING Parameter 'arg' unfilled
    """.trimIndent(), "lib.py" to """
    from decorators import patch

    @patch("os.getcwd")
    def helper(arg): ...
    """.trimIndent(), "decorators.py" to """
    def patch(target):
        return lambda func: func
    """.trimIndent())

  @Test
  fun `call in another file passes no argument for the mock`() = test("""
    from lib import helper

    helper(1)
    """.trimIndent(), "lib.py" to """
    from unittest import mock

    class Host:
        def check(self) -> None: ...

    @mock.patch.object(Host, "check")
    def helper(arg, mock_check): ...
    """.trimIndent())
}
