// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests.targets.java

import com.intellij.execution.ExecutionTestOptions
import com.intellij.execution.PsiLocation
import com.intellij.execution.ShortenCommandLine
import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.junit.JUnitConfiguration
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.Key
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Create a subclass to briefly test a compatibility of some Run Target with Java run configurations.
 *
 * Each test runs once for each [ExecutionMode]. Put `@TestApplication` on the subclass.
 * The main module of the test is on the `targetApp` test app. See [javaTargetTestFixture].
 * A subclass that changes the project setup overrides [createExecutionOptions].
 */
@TestOnly
@ParameterizedClass(name = "{0}")
@EnumSource(ExecutionMode::class)
abstract class JavaTargetTestBase(protected val executionMode: ExecutionMode) {
  /** A [com.intellij.execution.target.ContributedConfigurationBase.displayName] or null for the local target. */
  abstract val targetName: String?

  /** One test checks that the being launched on the target, a test application can read the file at this path. */
  abstract val targetFilePath: String

  /** Expected contents of [targetFilePath]. */
  abstract val targetFileContent: String

  @TempDir
  protected lateinit var tempDir: Path

  private val javaTargetFixture = javaTargetTestFixture(TARGET_APP_PATH, executionMode, { module ->
    initializeSampleModule(module, ModuleRootManager.getInstance(module).contentRoots.single())
  }, createExecutionOptions())

  /**
   * Gives the options of the execution fixture inside. The base class calls it in its constructor,
   * so an override reads the state of the subclass only in the option callbacks.
   */
  protected open fun createExecutionOptions(): ExecutionTestOptions = ExecutionTestOptions()

  protected val javaTarget: JavaTargetTestFixture
    get() = javaTargetFixture.get()

  protected val project get() = javaTarget.project

  protected val module get() = javaTarget.module

  protected val testAppPath: String get() = javaTarget.testAppPath

  protected fun getExecutor() = javaTarget.executor

  protected fun getTestClass(className: String) = javaTarget.getTestClass(className)

  private fun processOutputReader(demandZeroExitCode: Boolean = true, filter: (ProcessEvent, Key<*>) -> Boolean) =
    javaTarget.processOutputReader(demandZeroExitCode, filter)

  private fun doTestJUnitRunConfiguration(runConfiguration: JUnitConfiguration, expectedTestsResultExported: String) {
    javaTarget.doTestJUnitRunConfiguration(runConfiguration, expectedTestsResultExported)
  }

  companion object {
    /** The directory of the `targetApp` test app. */
    @JvmStatic
    val TARGET_APP_PATH: String
      get() {
        if (BazelTestUtil.isUnderBazelTest) {
          return BazelTestUtil.getFileFromBazelRuntime("@community//platform/remote-servers/target-integration-tests:targetApp").toString()
        }
        return "${PlatformTestUtil.getCommunityPath()}/platform/remote-servers/target-integration-tests/targetApp"
      }
  }

  @Test
  fun `test can read file at target`(): Unit = runBlocking {
    if (executionMode != ExecutionMode.RUN) return@runBlocking
    doTestCanReadFileAtTarget(ShortenCommandLine.NONE)
  }

  @Test
  fun `test can read file at target with manifest shortener`(): Unit = runBlocking {
    if (executionMode != ExecutionMode.RUN) return@runBlocking
    doTestCanReadFileAtTarget(ShortenCommandLine.MANIFEST)
  }

  @Test
  fun `test can read file at target with args file shortener`(): Unit = runBlocking {
    if (executionMode != ExecutionMode.RUN) return@runBlocking
    doTestCanReadFileAtTarget(ShortenCommandLine.ARGS_FILE)
  }

  private suspend fun doTestCanReadFileAtTarget(shortenCommandLine: ShortenCommandLine) {
    val cwd = Files.createTempDirectory(tempDir, "cwd")
    val executor = DefaultRunExecutor.getRunExecutorInstance()
    val executionEnvironment: ExecutionEnvironment = withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
      ExecutionEnvironmentBuilder(project, executor)
        .runProfile(
          ApplicationConfiguration("CatRunConfiguration", project).also { conf ->
            conf.setModule(module)
            conf.workingDirectory = cwd.toString()
            conf.mainClassName = "Cat"
            conf.programParameters = targetFilePath
            conf.defaultTargetName = targetName
            conf.shortenCommandLine = shortenCommandLine
          }
        )
        .build()
    }
    val textDeferred = processOutputReader { _, outputType -> ProcessOutputType.isStdout(outputType) }
    withDeletingExcessiveEditors {
      withTimeout(30_000) {
        CompletableDeferred<RunContentDescriptor>()
          .also { deferred ->
            executionEnvironment.setCallback { deferred.complete(it) }
            withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
              executionEnvironment.runner.execute(executionEnvironment)
            }
          }
          .await()
      }
    }
    val text = withTimeout(30_000) { textDeferred.await() }
    assertThat(text).isEqualTo(targetFileContent)
  }

  @Test
  fun `test java application`(): Unit = runBlocking {
    val cwd = Files.createTempDirectory(tempDir, "cwd")
    val executionEnvironment: ExecutionEnvironment = withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
      ExecutionEnvironmentBuilder(project, getExecutor()).runProfile(
        ApplicationConfiguration("CatRunConfiguration", project).also { conf ->
          conf.setModule(module)
          conf.workingDirectory = cwd.toString()
          conf.mainClassName = "Cat"
          conf.programParameters = targetFilePath
          conf.defaultTargetName = targetName
        }
      )
        .build()
    }

    if (executionMode == ExecutionMode.DEBUG) {
      javaTarget.debugger.createBreakpoints(runReadAction {
        getTestClass("Cat").containingFile
      })
    }

    val textDeferred = processOutputReader filter@{ event, outputType ->
      val text = event.text ?: return@filter false
      when {
        ProcessOutputType.isStdout(outputType) ->
          // For some reason this string appears in stdout. Don't know whether it should appear or not.
          !text.startsWith("Listening for transport ")
        ProcessOutputType.isSystem(outputType) -> text.startsWith("Debugger")
        else -> false
      }
    }

    withDeletingExcessiveEditors {
      withTimeout(30_000) {
        CompletableDeferred<RunContentDescriptor>()
          .also { deferred ->
            executionEnvironment.setCallback { deferred.complete(it) }
            withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
              executionEnvironment.runner.execute(executionEnvironment)
            }
          }
          .await()
      }
    }
    val text = withTimeout(30_000) { textDeferred.await() }
    val expectedText = when (executionMode) {
      ExecutionMode.DEBUG -> "Debugger: $targetFileContent\n$targetFileContent"
      else -> targetFileContent
    }
    assertThat(text).isEqualTo(expectedText)
  }

  private suspend inline fun withDeletingExcessiveEditors(handler: () -> Unit) {
    val editorFactory = EditorFactory.getInstance()
    val editorsBefore = editorFactory.allEditors.filterTo(hashSetOf()) { it.project === project }
    try {
      handler()
    }
    finally {
      withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
        for (editor in editorFactory.allEditors) {
          if (editor.project === project && editor !in editorsBefore) {
            editorFactory.releaseEditor(editor)
          }
        }
      }
    }
  }

  @Test
  fun `test junit tests - run all`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_PACKAGE)

    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"2\" />\n" +
                                                              "  <count name=\"failed\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://AlsoTest\" name=\"AlsoTest\" status=\"failed\">\n" +
                                                              "    <test locationUrl=\"java:test://AlsoTest/testShouldFail\" name=\"testShouldFail()\" metainfo=\"\" status=\"failed\">\n" +
                                                              "      <diff actual=\"5\" expected=\"4\" />\n" +
                                                              "      <output type=\"stdout\">Debugger: testShouldFail() reached</output>\n" +
                                                              "      <output type=\"stderr\">org.opentest4j.AssertionFailedError: \n" +
                                                              "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:54)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.failNotEqual(AssertEquals.java:195)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:152)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:147)\n" +
                                                              "\tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:326)\n" +
                                                              "\tat AlsoTest.testShouldFail(AlsoTest.java:12)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke0(Native Method)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke(</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run single test`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    val alsoTestClass = getTestClass("AlsoTest")

    val runConfiguration = readAction {
      createJUnitConfiguration(JUnitConfiguration.TEST_CLASS).also { conf ->
        conf.persistentData.setMainClass(alsoTestClass)
      }
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"failed\" value=\"1\" />\n" +
                                                              "  <root name=\"AlsoTest\" location=\"java:suite://AlsoTest\" />\n" +
                                                              "  <test locationUrl=\"java:test://AlsoTest/testShouldFail\" name=\"testShouldFail()\" metainfo=\"\" status=\"failed\">\n" +
                                                              "    <diff actual=\"5\" expected=\"4\" />\n" +
                                                              "    <output type=\"stdout\">Debugger: testShouldFail() reached</output>\n" +
                                                              "    <output type=\"stderr\">org.opentest4j.AssertionFailedError: \n" +
                                                              "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:54)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.failNotEqual(AssertEquals.java:195)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:152)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:147)\n" +
                                                              "\tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:326)\n" +
                                                              "\tat AlsoTest.testShouldFail(AlsoTest.java:12)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke0(Native Method)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke(</output>\n" +
                                                              "  </test>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run tests in directory`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_DIRECTORY).also { conf ->
      conf.persistentData.dirName = "$testAppPath/tests"
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"2\" />\n" +
                                                              "  <count name=\"failed\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://AlsoTest\" name=\"AlsoTest\" status=\"failed\">\n" +
                                                              "    <test locationUrl=\"java:test://AlsoTest/testShouldFail\" name=\"testShouldFail()\" metainfo=\"\" status=\"failed\">\n" +
                                                              "      <diff actual=\"5\" expected=\"4\" />\n" +
                                                              "      <output type=\"stdout\">Debugger: testShouldFail() reached</output>\n" +
                                                              "      <output type=\"stderr\">org.opentest4j.AssertionFailedError: \n" +
                                                              "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:54)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.failNotEqual(AssertEquals.java:195)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:152)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:147)\n" +
                                                              "\tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:326)\n" +
                                                              "\tat AlsoTest.testShouldFail(AlsoTest.java:12)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke0(Native Method)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke(</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run tests by pattern`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_PATTERN).also { conf ->
      conf.persistentData.setPatterns(LinkedHashSet(listOf("^So.*")))
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run test method by pattern`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_PATTERN).also { conf ->
      conf.persistentData.setPatterns(LinkedHashSet(listOf("SomeTest,testSomething")))
    }

    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }

  private fun createJUnitConfiguration(testObject: String) = JUnitConfiguration("JUnit tests Run Configuration", project).also { conf ->
    conf.setModule(module)
    conf.defaultTargetName = targetName
    conf.persistentData.TEST_OBJECT = testObject
  }

  @Test
  fun `test junit tests - run test method`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    val runConfiguration = readAction {
      createJUnitConfiguration(JUnitConfiguration.TEST_METHOD).also { conf ->
        conf.persistentData.setTestMethod(PsiLocation.fromPsiElement(getTestClass("AlsoTest").findMethodsByName("testShouldFail", false)[0]))
      }
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"failed\" value=\"1\" />\n" +
                                                              "  <root name=\"AlsoTest\" location=\"java:suite://AlsoTest\" />\n" +
                                                              "  <test locationUrl=\"java:test://AlsoTest/testShouldFail\" name=\"testShouldFail()\" metainfo=\"\" status=\"failed\">\n" +
                                                              "    <diff actual=\"5\" expected=\"4\" />\n" +
                                                              "    <output type=\"stdout\">Debugger: testShouldFail() reached</output>\n" +
                                                              "    <output type=\"stderr\">org.opentest4j.AssertionFailedError: \n" +
                                                              "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:54)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.failNotEqual(AssertEquals.java:195)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:152)\n" +
                                                              "\tat org.junit.jupiter.api.AssertEquals.assertEquals(AssertEquals.java:147)\n" +
                                                              "\tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:326)\n" +
                                                              "\tat AlsoTest.testShouldFail(AlsoTest.java:12)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke0(Native Method)\n" +
                                                              "\tat java.base/jdk.internal.reflect.NativeMethodAccessorImpl.invoke(</output>\n" +
                                                              "  </test>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run tagged tests`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_TAGS).also { conf ->
      conf.persistentData.tags = "selected"
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }

  @Test
  fun `test junit tests - run tests by uniqueId`() {
    val runConfiguration = createJUnitConfiguration(JUnitConfiguration.TEST_UNIQUE_ID).also { conf ->
      conf.persistentData.setUniqueIds("[engine:junit-jupiter]/[class:SomeTest]")
    }

    @Suppress("SpellCheckingInspection")
    doTestJUnitRunConfiguration(runConfiguration = runConfiguration,
                                expectedTestsResultExported = "<testrun name=\"JUnit tests Run Configuration\">\n" +
                                                              "  <count name=\"total\" value=\"1\" />\n" +
                                                              "  <count name=\"passed\" value=\"1\" />\n" +
                                                              "  <root name=\"&lt;default package&gt;\" location=\"java:suite://&lt;default package&gt;\" />\n" +
                                                              "  <suite locationUrl=\"java:suite://SomeTest\" name=\"SomeTest\" status=\"passed\">\n" +
                                                              "    <test locationUrl=\"java:test://SomeTest/testSomething\" name=\"testSomething()\" metainfo=\"\" status=\"passed\">\n" +
                                                              "      <output type=\"stdout\">Debugger: testSomething() reached</output>\n" +
                                                              "    </test>\n" +
                                                              "  </suite>\n" +
                                                              "</testrun>")
  }
}
