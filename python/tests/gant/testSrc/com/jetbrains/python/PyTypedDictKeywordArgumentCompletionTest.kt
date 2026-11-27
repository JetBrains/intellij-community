// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeCompletion
@Layers.Functional
class PyTypedDictKeywordArgumentCompletionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @TestFor(issues = ["PY-90617"])
  @Test
  fun testOffersClassParameters() {
    val variants = complete("from typing import TypedDict\nclass Movie(TypedDict, <caret>)")
    assertThat(variants).contains("total=", "closed=", "extra_items=")
  }

  @TestFor(issues = ["PY-90617"])
  @Test
  fun testExcludesAlreadyPresentParameter() {
    val variants = complete("from typing import TypedDict\nclass Movie(TypedDict, closed=True, <caret>)")
    assertThat(variants).contains("total=", "extra_items=")
    assertThat(variants).doesNotContain("closed=")
  }

  @TestFor(issues = ["PY-90617"])
  @Test
  fun testNotOfferedForNonTypedDictClass() {
    val variants = complete("class Movie(object, <caret>)")
    assertThat(variants).doesNotContain("total=", "closed=", "extra_items=")
  }

  private fun complete(source: String): List<String> {
    py.fixture.configureByText("a.py", source)
    py.fixture.completeBasic()
    return py.fixture.lookupElementStrings ?: emptyList()
  }
}
