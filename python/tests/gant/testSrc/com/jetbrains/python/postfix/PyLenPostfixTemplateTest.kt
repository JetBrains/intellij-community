// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/postfix/len")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
class PyLenPostfixTemplateTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val postfix by pyPostfixTemplateFixture(moduleFixture, "len/")

  @Test
  fun testString(): Unit = postfix.doTest()

  @Test
  fun testList(): Unit = postfix.doTest()

  @Test
  fun testDict(): Unit = postfix.doTest()

  @Test
  fun testTuple(): Unit = postfix.doTest()

  @Test
  fun testSized(): Unit = postfix.doTest()

  @Test
  fun testSizedClassObj(): Unit = postfix.doTest()

  @Test
  fun testAsExpr(): Unit = postfix.doTest()

  @Test
  fun testNotSized(): Unit = postfix.doTest()
}
