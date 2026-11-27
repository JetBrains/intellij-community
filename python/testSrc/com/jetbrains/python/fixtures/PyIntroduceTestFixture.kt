// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyIntroduceTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.Consumer
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.refactoring.introduce.IntroduceHandler
import com.jetbrains.python.refactoring.introduce.IntroduceOperation
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.function.Supplier

/**
 * Creates a [PyIntroduceTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. [handler]
 * creates a new handler of the refactoring for each call. The test data is in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@TestOnly
fun pyIntroduceFixture(
  moduleFixture: TestFixture<Module>,
  handler: Supplier<IntroduceHandler>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyIntroduceTestFixture> = pyTestFixture("pyIntroduceFixture", moduleFixture, testDataPath) { fixture, testMethodName ->
  PyIntroduceTestFixture(fixture, testMethodName, handler)
}

/**
 * The introduce refactoring checks on a [PyTestFixture]: each check configures `<test name>.py`, runs the introduce
 * refactoring of the handler, and compares the result with `<test name>.after.py`. Create it with [pyIntroduceFixture].
 *
 * The refactoring runs on the EDT, from the change of the editor settings to the check of the result.
 */
@TestOnly
class PyIntroduceTestFixture internal constructor(
  fixture: CodeInsightTestFixture,
  testMethodName: String,
  private val handler: Supplier<IntroduceHandler>,
) : PyTestFixture(fixture, testMethodName) {

  /** A new handler of the refactoring, see [pyIntroduceFixture]. */
  fun createHandler(): IntroduceHandler = handler.get()

  fun doTestSuggestions(parentClass: Class<out PyExpression>, vararg expectedNames: String) {
    val names = buildSuggestions(parentClass)
    for (expectedName in expectedNames) {
      assertTrue(names.contains(expectedName), StringUtil.join(names, ", "))
    }
  }

  fun buildSuggestions(parentClass: Class<out PyExpression>): Collection<String> {
    fixture.configureByFile(getTestName(true) + ".py")
    val handler = createHandler()
    // The caret, the PSI and the name suggestions: all need a read action off the EDT.
    return ReadAction.computeBlocking<Collection<String>, RuntimeException> {
      val expr = PsiTreeUtil.getParentOfType(fixture.file.findElementAt(fixture.caretOffset), parentClass)
      assertNotNull(expr)
      handler.getSuggestedNames(expr!!)
    }
  }

  fun doTest() {
    doTest(null)
  }

  fun doTest(customization: Consumer<IntroduceOperation>?) {
    fixture.configureByFile(getTestName(true) + ".py")
    runInEdtAndWait {
      val inplaceEnabled = fixture.editor.settings.isVariableInplaceRenameEnabled
      try {
        fixture.editor.settings.isVariableInplaceRenameEnabled = false
        val handler = createHandler()
        val operation = IntroduceOperation(fixture.project, fixture.editor, fixture.file, "a")
        operation.setReplaceAll(true)
        customization?.consume(operation)
        handler.performAction(operation)
        fixture.checkResultByFile(getTestName(true) + ".after.py")
      }
      finally {
        fixture.editor.settings.isVariableInplaceRenameEnabled = inplaceEnabled
      }
    }
  }

  fun doTestInplace(customization: Consumer<IntroduceOperation>?) {
    val name = getTestName(true)
    fixture.configureByFile("$name.py")
    runInEdtAndWait {
      val enabled = fixture.editor.settings.isVariableInplaceRenameEnabled
      try {
        TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)
        fixture.editor.settings.isVariableInplaceRenameEnabled = true

        val handler = createHandler()
        val introduceOperation = IntroduceOperation(fixture.project, fixture.editor, fixture.file, "a")
        introduceOperation.setReplaceAll(true)
        customization?.consume(introduceOperation)
        handler.performAction(introduceOperation)

        WriteCommandAction.runWriteCommandAction(fixture.project) {
          val state = TemplateManagerImpl.getTemplateState(fixture.editor)
          checkNotNull(state)
          state.gotoEnd(false)
        }

        fixture.checkResultByFile("$name.after.py", true)
      }
      finally {
        fixture.editor.settings.isVariableInplaceRenameEnabled = enabled
      }
    }
  }
}
