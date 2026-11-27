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
class PyComprehensionPostfixTemplateTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val postfix by pyPostfixTemplateFixture(moduleFixture, "")

  @Test
  fun testList(): Unit = postfix.doTest("[1, 2, 3].compl<caret>", "[e for e in [1, 2, 3]]\n")

  @Test
  fun testSet(): Unit = postfix.doTest("[1, 2, 3].comps<caret>", "{e for e in [1, 2, 3]}\n")

  @Test
  fun testGenerator(): Unit = postfix.doTest("[1, 2, 3].compg<caret>", "(e for e in [1, 2, 3])\n")

  @Test
  fun testDict(): Unit = postfix.doTest("[1, 2, 3].compd<caret>", "{e: e for e in [1, 2, 3]}\n")
}
