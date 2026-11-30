// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.testIntegration

import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.testframework.JavaTestLocator
import com.intellij.execution.testframework.actions.TestDiffContent
import com.intellij.execution.testframework.actions.TestDiffRequestProcessor
import com.intellij.execution.testframework.sm.runner.MockRuntimeConfiguration
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.SMTestProxy.SMRootTestProxy
import com.intellij.openapi.ListSelection
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.projectRoots.ex.JavaSdkUtil
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ArrayUtilRt
import com.intellij.util.PathUtil
import com.intellij.util.asSafely
import com.intellij.util.containers.ContainerUtil
import org.apiguardian.api.API
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.jspecify.annotations.NullMarked
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.platform.commons.JUnitException
import org.opentest4j.MultipleFailuresError
import java.util.function.Consumer

/**
 * The fixture of the tests of the test diff update. Create it with [jvmTestDiffUpdateFixture].
 *
 * Each helper configures the test file, makes the diff of a failed test, changes a document, and checks the result.
 */
@TestOnly
class JvmTestDiffUpdateFixture internal constructor(
  /**
   * The code insight fixture of the test. Each test gets a new heavy project.
   */
  val fixture: JavaCodeInsightTestFixture,
) {
  private fun createDiffRequest(
    before: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
    /** Overrides the location URL, for a test whose class is not the file's top-level one. */
    location: String? = null,
  ): SimpleDiffRequest {
    fixture.configureByText("$testClass.$fileExt", before)
    val root = SMRootTestProxy()
    val configuration = MockRuntimeConfiguration(fixture.project)
    root.testConsoleProperties = SMTRunnerConsoleProperties(configuration, "framework", DefaultRunExecutor())
    val testProxy = SMTestProxy(testName, false, location ?: "java:test://$testClass/$testName").apply {
      locator = JavaTestLocator.INSTANCE
      setTestFailed("fail", stackTrace, true)
    }
    root.addChild(testProxy)
    val hyperlink = testProxy.createHyperlink(expected, actual, null, null, true)
    val requestProducer = TestDiffRequestProcessor.createRequestChain(
      fixture.project, ListSelection.createSingleton(hyperlink)
    ).requests.first()
    val diff = requestProducer.process(UserDataHolderBase(), EmptyProgressIndicator()) as SimpleDiffRequest
    // A diff viewer assigns the contents on the EDT.
    runInEdtAndWait { diff.onAssigned(true) }
    return diff
  }

  private fun getDiffDocument(request: SimpleDiffRequest) = request.contents.firstOrNull().asSafely<DocumentContent>()?.document?.apply {
    setReadOnly(false)
  }!!

  fun checkHasNoDiff(
    before: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
  ) {
    val request = createDiffRequest(before, testClass, testName, expected, actual, stackTrace, fileExt)
    assertNull(request.contents.firstOrNull { it is TestDiffContent })
  }

  /**
   * Checks that the diff numbers its first line as [line] of the test file, before and after the accept of the diff.
   * The gutter converts the line numbers during paint, where it cannot take the read lock.
   */
  fun checkFirstLineNumber(
    before: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
    line: Int,
  ) {
    val request = createDiffRequest(before, testClass, testName, expected, actual, stackTrace, fileExt)
    val converter = request.contents.first().getUserData(DiffUserDataKeysEx.LINE_NUMBER_CONVERTOR)!!
    val lockAccesses = ContainerUtil.createConcurrentList<Throwable>()
    // Paint holds no lock. The thread of the test holds no lock either.
    fun convertFirstLine(): Int = ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited(
      "The gutter paints the line numbers", { lockAccesses += it }) { converter.applyAsInt(0) }

    assertEquals(line, convertFirstLine())
    val document = getDiffDocument(request)
    WriteCommandAction.runWriteCommandAction(fixture.project, Runnable { document.replaceString(0, document.textLength, actual) })
    assertEquals(line, convertFirstLine())
    assertThat(lockAccesses).isEmpty()
  }

  fun checkAcceptFullDiff(
    before: String,
    after: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
    location: String? = null,
  ) {
    checkChangeDiff(before, after, testClass, testName, expected, actual, stackTrace, fileExt, location) { document ->
      document.replaceString(0, document.textLength, actual)
    }
  }

  fun checkChangeDiff(
    before: String,
    after: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
    location: String? = null,
    change: (Document) -> Unit,
  ) {
    val request = createDiffRequest(before, testClass, testName, expected, actual, stackTrace, fileExt, location)
    val document = getDiffDocument(request)
    WriteCommandAction.runWriteCommandAction(fixture.project, Runnable { change(document) })
    assertEquals(after, fixture.file.text)
  }

  fun checkPhysicalDiff(
    before: String,
    after: String,
    diffAfter: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    fileExt: String,
    change: (Document) -> Unit,
  ) {
    val request = createDiffRequest(before, testClass, testName, expected, actual, stackTrace, fileExt)
    val physDocument = PsiDocumentManager.getInstance(fixture.project).getDocument(fixture.file)!!
    val diffDocument = getDiffDocument(request)
    runInEdtAndWait {
      WriteCommandAction.runWriteCommandAction(fixture.project, Runnable { change(physDocument) })
      PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()
    }
    assertEquals(after, fixture.file.text)
    assertEquals(diffAfter, diffDocument.text)
  }
}

/**
 * Creates a [JvmTestDiffUpdateFixture] with a new heavy project for each test.
 * The module has the JUnit 4 and the JUnit 6 libraries. [tune] adds more to the module.
 * Declare the result as an instance field.
 */
@TestOnly
fun jvmTestDiffUpdateFixture(tune: Consumer<JavaModuleFixtureBuilder<*>> = Consumer { }): TestFixture<JvmTestDiffUpdateFixture> =
  testFixture("jvmTestDiffUpdateFixture") {
    val fixture = javaModuleCodeInsightFixture(PathManager.getHomePath(), true) { moduleBuilder ->
      moduleBuilder.addLibrary("junit4", *ArrayUtilRt.toStringArray(JavaSdkUtil.getJUnit4JarPaths()))
      // The Jupiter assert takes the message as the last argument, so the fixtures need the Jupiter API too.
      moduleBuilder.addLibrary("junit6",
                               PathUtil.getJarPathForClass(Assertions::class.java), // api
                               PathUtil.getJarPathForClass(JUnitException::class.java), // common
                               PathUtil.getJarPathForClass(API::class.java), // apiguardian
                               PathUtil.getJarPathForClass(NullMarked::class.java), // jspecify
                               PathUtil.getJarPathForClass(MultipleFailuresError::class.java) // opentest4j
      )
      tune.accept(moduleBuilder)
    }.init()
    initialized(JvmTestDiffUpdateFixture(fixture)) {}
  }
