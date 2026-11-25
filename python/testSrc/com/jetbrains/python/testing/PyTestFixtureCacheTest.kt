// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ReadAction
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.testing.pyTestFixtures.TEST_FIXTURE_DECORATOR_NAMES
import com.jetbrains.python.testing.pyTestFixtures.findDecoratorsByName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
@TestFor(issues = ["PY-81952"])
class PyTestFixtureCacheTest : PyCodeInsightTestCase() {
  @Test
  fun reusesDecoratorScanUntilPsiChanges() {
    myFixture.addFileToProject("conftest.py", """
      import pytest

      @pytest.fixture
      def first():
          return 1
    """.trimIndent())

    ReadAction.run<RuntimeException> {
      val counts = PyCodeInsightCounters.countOnCurrentThread {
        repeat(2) {
          val decorators = findDecoratorsByName(myFixture.module, TEST_FIXTURE_DECORATOR_NAMES)
          assertEquals(listOf("first"), decorators.map { it.target?.name })
        }
      }
      assertEquals(1L, counts.getValue(Counter.FIXTURE_INDEX_SCANS))
    }

    myFixture.addFileToProject("more.py", """
      import pytest

      @pytest.fixture
      def second():
          return 2
    """.trimIndent())

    ReadAction.run<RuntimeException> {
      val counts = PyCodeInsightCounters.countOnCurrentThread {
        repeat(2) {
          val decorators = findDecoratorsByName(myFixture.module, TEST_FIXTURE_DECORATOR_NAMES)
          assertEquals(listOf("first", "second"), decorators.map { it.target?.name }.sortedBy { it })
        }
      }
      assertEquals(1L, counts.getValue(Counter.FIXTURE_INDEX_SCANS))
    }
  }
}
