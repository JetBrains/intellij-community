// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyClassRefactoringTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.stubs.PyClassNameIndex
import com.jetbrains.python.refactoring.classes.membersManager.MembersManager
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Creates a [PyClassRefactoringTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. It
 * names the test data directory in `refactoring/` with [refactoringName]. The test data is in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyClassRefactoringFixture(
  moduleFixture: TestFixture<Module>,
  refactoringName: String,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyClassRefactoringTestFixture> = pyTestFixture("pyClassRefactoringFixture", moduleFixture, testDataPath) { fixture, testMethodName ->
  PyClassRefactoringTestFixture(fixture, testMethodName, refactoringName)
}

/**
 * The class refactoring helpers on a [PyTestFixture]: the lookup of the classes and their members, and the
 * multi-file configure and check. Create it with [pyClassRefactoringFixture].
 *
 * The lookups read the stub index and the PSI in a read action. [moveViaProcessor] runs the processor on the EDT.
 */
@TestOnly
class PyClassRefactoringTestFixture internal constructor(
  fixture: CodeInsightTestFixture,
  testMethodName: String,
  private val refactoringName: String,
) : PyTestFixture(fixture, testMethodName) {

  /**
   * Finds the member info of [memberName] in the class [clazzName]. See [findMember] for the form of [memberName].
   */
  fun findMemberInfo(clazzName: String, memberName: String): PyMemberInfo<PyElement> {
    val clazz = findClass(clazzName)
    val member = findMember(clazzName, memberName)
    return ReadAction.computeBlocking<PyMemberInfo<PyElement>, RuntimeException> { MembersManager.findMember(clazz, member) }
  }

  /**
   * Finds the member [memberName] of the class [className]. A name that starts with `.` is a method, a name that starts
   * with `#` is an attribute, and any other name is a parent class.
   */
  fun findMember(className: String, memberName: String): PyElement {
    val result: PyElement? =
      if (memberName.contains(".")) findMethod(className, memberName.substring(1))
      else if (memberName.contains("#")) findField(className, memberName.substring(1))
      else findClass(memberName)
    assertNotNull(result, String.format("No member %s found in class %s", memberName, className))
    return result!!
  }

  private fun findField(className: String, memberName: String): PyElement? {
    val aClass = findClass(className)
    return ReadAction.computeBlocking<PyElement?, RuntimeException> {
      aClass.findClassAttribute(memberName, false, null) ?: aClass.findInstanceAttribute(memberName, false)
    }
  }

  private fun findMethod(className: String, name: String): PyFunction? {
    val clazz = findClass(className)
    return ReadAction.computeBlocking<PyFunction?, RuntimeException> { clazz.findMethodByName(name, false, null) }
  }

  /** Finds the one class [name] in the project. */
  fun findClass(name: String): PyClass {
    val classes = ReadAction.computeBlocking<Collection<PyClass>, RuntimeException> { PyClassNameIndex.find(name, fixture.project, false) }
    assertThat(String.format("Expected one class named %s", name), classes, Matchers.hasSize(1))
    return classes.iterator().next()
  }

  /** Runs [processor] in a write action in a command on the EDT. */
  fun moveViaProcessor(project: Project, processor: BaseRefactoringProcessor) {
    runInEdtAndWait {
      CommandProcessor.getInstance().executeCommand(project, { ApplicationManager.getApplication().runWriteAction(processor) }, null, null)
    }
  }

  /**
   * Copies the files [fileNamesNoExtensions] with the extension `py` from [getMultiFileBaseName] to the project. Call it
   * before the refactoring, and call [checkMultiFile] after it.
   */
  fun configureMultiFile(vararg fileNamesNoExtensions: String) {
    val baseName = getMultiFileBaseName() + "/"
    for (fileNameNoExtension in fileNamesNoExtensions) {
      val fileNameBefore = String.format("%s.py", fileNameNoExtension)
      fixture.copyFileToProject(baseName + fileNameBefore, fileNameBefore)
    }
  }

  /** Checks the files [fileNamesNoExtensions] after the refactoring, see [configureMultiFile]. */
  fun checkMultiFile(vararg fileNamesNoExtensions: String) {
    for (fileNameNoExtension in fileNamesNoExtensions) {
      val fileNameAfter = String.format("%s.after.py", fileNameNoExtension)
      val fileNameBefore = String.format("%s.py", fileNameNoExtension)
      fixture.checkResultByFile(fileNameBefore, "/" + getMultiFileBaseName() + "/" + fileNameAfter, true)
    }
  }

  /** The test data directory of the test: `refactoring/<refactoring name>/<test name>`. */
  fun getMultiFileBaseName(): String = "refactoring/" + refactoringName + "/" + getTestName(true)
}
