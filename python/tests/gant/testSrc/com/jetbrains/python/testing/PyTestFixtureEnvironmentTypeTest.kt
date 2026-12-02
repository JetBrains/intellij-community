// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.testing.pyTestFixtures.PyTextFixtureTypeProvider
import org.junit.jupiter.api.Test

/** A fixture parameter gets the type of its fixture when the environment has pytest, or when pytest is the test runner. */
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
@TestFor(issues = ["PY-94431"], classes = [PyTextFixtureTypeProvider::class])
class PyTestFixtureEnvironmentTypeTest : PyCodeInsightTestCase() {
  @Test
  fun `a fixture parameter has the type of the fixture when pytest is in the project`() = test(
    """
    import pytest

    @pytest.fixture
    def number() -> int: ...

    @pytest.fixture
    def doubled(number):
        return number
    #          └ TYPE int
    """,
    "pytest.py" to "def fixture(function): return function",
  )

  @Test
  @UsePyTestRunner
  fun `a fixture parameter has the type of the fixture when pytest is the test runner`() = test(
    """
    def fixture(function): return function

    @fixture
    def number() -> int: ...

    def test_number(number):
        assert number
    #          └ TYPE int
    """,
  )
}
