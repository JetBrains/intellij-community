// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.postfix

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.postfix.PyAwaitPostfixTemplate
import com.jetbrains.python.fixtures.pyPostfixTemplateFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/postfix")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
@TestFor(issues = ["PY-84226"], classes = [PyAwaitPostfixTemplate::class])
class PyAwaitPostfixTemplateTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val postfix by pyPostfixTemplateFixture(moduleFixture, "")

  @Test
  fun testSimple(): Unit = postfix.doTest("async def f():\n    foo().await<caret>", "async def f():\n    await foo()")

  @Test
  fun testAsExpr(): Unit = postfix.doTest("async def f():\n    x = foo().await<caret>", "async def f():\n    x = await foo()")

  // "await" is only valid inside an async context, so the postfix must not expand elsewhere.
  @Test
  fun testNotApplicableInSyncFunction(): Unit = assertNotExpanded("def f():\n    foo().await<caret>")

  @Test
  fun testNotApplicableAtModuleLevel(): Unit = assertNotExpanded("foo().await<caret>")

  private fun assertNotExpanded(input: String) {
    postfix.fixture.configureByText("input.py", input)
    postfix.fixture.type("\t")
    val text = postfix.fixture.file.text
    assertTrue(text.contains("foo().await"), text)
  }
}
