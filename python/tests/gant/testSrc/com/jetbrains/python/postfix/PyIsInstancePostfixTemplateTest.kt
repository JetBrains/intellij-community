// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/postfix/isinstance")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
class PyIsInstancePostfixTemplateTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val postfix by pyPostfixTemplateFixture(moduleFixture, "isinstance/")

  @Test
  fun testSimple(): Unit = postfix.doTest()

  @Test
  fun testAsExpr(): Unit = postfix.doTest()

  @Test
  fun testQualified(): Unit = postfix.doTest()
}
