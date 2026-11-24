// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyPostfixTemplateTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.module.Module
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.jetbrains.python.PythonTestUtil
import org.jetbrains.annotations.TestOnly

/**
 * Creates a [PyPostfixTemplateTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. The
 * test data path is `postfix/<testDataDir>` in the Python test data.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@TestOnly
fun pyPostfixTemplateFixture(moduleFixture: TestFixture<Module>, testDataDir: String): TestFixture<PyPostfixTemplateTestFixture> =
  pyTestFixture("pyPostfixTemplateFixture", moduleFixture, PythonTestUtil.getTestDataPath() + "/postfix/" + testDataDir,
                ::PyPostfixTemplateTestFixture)

/**
 * The postfix template checks on a [PyTestFixture]: each check types a tab after the template at the caret.
 * Create it with [pyPostfixTemplateFixture].
 */
@TestOnly
class PyPostfixTemplateTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) :
  PyTestFixture(fixture, testMethodName) {

  /** Expands the template in `<test name>.py`, and checks the result against `<test name>_after.py`. */
  fun doTest() {
    fixture.configureByFile(getTestName(true) + ".py")
    fixture.type("\t")
    fixture.checkResultByFile(getTestName(true) + "_after" + ".py", true)
  }

  /** Expands the template in [input], and checks the result against [expected]. */
  fun doTest(input: String, expected: String) {
    fixture.configureByText("input.py", input)
    fixture.type("\t")
    fixture.checkResult(expected, true)
  }

  /** Expands `x.foo` after `x = <declaration>`, and checks that the result is `foo(x)`. */
  fun doSimpleTest(declaration: String) {
    doTest("x = %s\nx.foo<caret>\n".format(declaration), "x = %s\nfoo(x)\n".format(declaration))
  }
}
