// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PythonIncrementalParsingTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.module.Module
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.ParsingTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonTestUtil
import org.jetbrains.annotations.TestOnly
import java.io.File

private const val STATEMENTS_REGISTRY_KEY = "python.statement.lists.incremental.reparse"
private const val AST_LEAVES_REGISTRY_KEY = "python.ast.leaves.incremental.reparse"

/**
 * Creates a [PythonIncrementalParsingTestFixture] on the module of [moduleFixture], which comes from
 * [pyTestModuleFixture], with the test data in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pythonIncrementalParsingFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PythonIncrementalParsingTestFixture> =
  pyTestFixture("pythonIncrementalParsingFixture", moduleFixture, testDataPath, ::PythonIncrementalParsingTestFixture)

/**
 * The incremental reparse checks on a [PyTestFixture]: each check configures
 * `<source>/<source>.py`, replaces its text with `<source>/<new text>.new` with the incremental reparse of the statement
 * lists and the leaves, and compares the trees with `<test name>/after/<test name>.txt`. Create it with
 * [pythonIncrementalParsingFixture].
 */
@TestOnly
class PythonIncrementalParsingTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) :
  PyTestFixture(fixture, testMethodName) {

  fun doTest() {
    doTest(true, true)
  }

  fun doTest(sourceFileBaseName: String) {
    doTest(sourceFileBaseName, true, true)
  }

  fun doTest(checkInitialTreeForErrors: Boolean, checkFinalTreeForErrors: Boolean) {
    doTest(getTestName(true), checkInitialTreeForErrors, checkFinalTreeForErrors)
  }

  fun doTest(sourceFileBaseName: String, checkInitialTreeForErrors: Boolean, checkFinalTreeForErrors: Boolean) {
    doTest(sourceFileBaseName, getTestName(true), checkInitialTreeForErrors, checkFinalTreeForErrors)
  }

  fun doTest(sourceFileBaseName: String, newTextFileBaseName: String, checkInitialTreeForErrors: Boolean, checkFinalTreeForErrors: Boolean) {
    val statementListsRegistryFlag = Registry.`is`(STATEMENTS_REGISTRY_KEY)
    val leavesRegistryFlag = Registry.`is`(AST_LEAVES_REGISTRY_KEY)

    val sourceFileName = "$sourceFileBaseName/$sourceFileBaseName.py"
    fixture.configureByFile(sourceFileName)
    val newTextFileName = "$sourceFileBaseName/$newTextFileBaseName.new"
    try {
      Registry.get(STATEMENTS_REGISTRY_KEY).setValue(true)
      Registry.get(AST_LEAVES_REGISTRY_KEY).setValue(true)

      val newText = FileUtil.loadFile(File(testDataPath, newTextFileName)).replace("\r", "")
      // The check reads the PSI and commits the document, as on the EDT of the base.
      runInEdtAndWait {
        ParsingTestUtil.testIncrementalParsing(fixture.file, newText, getAnswersFilePath(), checkInitialTreeForErrors, checkFinalTreeForErrors)
      }
    }
    finally {
      Registry.get(STATEMENTS_REGISTRY_KEY).setValue(statementListsRegistryFlag)
      Registry.get(AST_LEAVES_REGISTRY_KEY).setValue(leavesRegistryFlag)
    }
  }

  /** The expected trees of the test: `<test name>/after/<test name>.txt`. */
  fun getAnswersFilePath(): String = FileUtil.join(testDataPath + "/" + getTestName(true), "after", getTestName(true) + ".txt")
}
