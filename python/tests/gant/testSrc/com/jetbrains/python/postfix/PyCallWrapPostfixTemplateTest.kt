// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.postfix

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyPostfixTemplateFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/postfix")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
class PyCallWrapPostfixTemplateTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val postfix by pyPostfixTemplateFixture(moduleFixture, "")

  @Test
  fun testStr(): Unit = postfix.doTest("x = 1\nx.str<caret>", "x = 1\nstr(x)")

  @Test
  fun testList(): Unit = postfix.doTest("x = []\nx.list<caret>", "x = []\nlist(x)")

  @Test
  fun testSet(): Unit = postfix.doTest("x = []\nx.set<caret>", "x = []\nset(x)")

  @Test
  fun testDict(): Unit = postfix.doTest("x = []\nx.dict<caret>", "x = []\ndict(x)")

  @Test
  fun testTuple(): Unit = postfix.doTest("x = []\nx.tuple<caret>", "x = []\ntuple(x)")
}
