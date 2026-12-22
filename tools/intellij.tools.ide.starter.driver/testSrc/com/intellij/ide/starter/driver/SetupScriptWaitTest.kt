package com.intellij.ide.starter.driver

import com.intellij.driver.client.Driver
import com.intellij.driver.client.impl.DriverCallException
import com.intellij.driver.model.DriverIllegalStateException
import com.intellij.driver.model.ProductVersion
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.engine.CommandsRunner
import com.intellij.ide.starter.driver.engine.syncVfsAfterProjectFilesRestore
import com.intellij.ide.starter.driver.engine.waitForSetupScript
import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.runner.IDECommandLine
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.runner.Starter
import com.intellij.ide.starter.testContextCache.TestContextCache
import com.intellij.ide.starter.testContextCache.cachedProjectConfiguration
import com.intellij.ide.starter.testContextCache.createDummyTestContext
import com.intellij.ide.starter.testContextCache.newTestContextFromCache
import com.intellij.ide.starter.testContextCache.withTestHomes
import com.intellij.tools.ide.performanceTesting.commands.CommandChain
import com.intellij.tools.ide.performanceTesting.commands.syncRestoredProjectFiles
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

class SetupScriptWaitTest {
  @TempDir
  lateinit var tempDir: Path

  private var calls = 0
  private var isConnected = true

  /** The number of [calls] at each VFS refresh. */
  private val callsBeforeVfsRefresh = mutableListOf<Int>()

  /** The log synchronizer of the run stays registered until its driver has no connection. */
  @AfterEach
  fun disconnect() {
    isConnected = false
  }

  @Test
  fun `a run waits until the setup script has ended`() {
    backgroundRun { calls == 3 }.waitForSetupScript()

    assertEquals(3, calls)
  }

  @Test
  fun `a run without a setup script does not wait`() {
    backgroundRun(setupCommands = CommandChain()) { false }.waitForSetupScript()

    assertEquals(0, calls)
  }

  @Test
  fun `a run without a project does not wait`() {
    backgroundRun(commandLine = { IDECommandLine.StartIdeWithoutProject }) { false }.waitForSetupScript()

    assertEquals(0, calls)
  }

  @Test
  fun `a run of an IDE with an older performance plugin does not wait`() {
    backgroundRun {
      throw DriverCallException("Error on remote driver call", IllegalStateException("No method 'hasSetupScriptFinished'"))
    }.waitForSetupScript()

    assertEquals(1, calls)
  }

  @Test
  fun `another failure of the call fails the run`() {
    val failure = DriverCallException("Error on remote driver call", RuntimeException("The connection is lost"))

    val thrown = assertThrows(DriverCallException::class.java) { backgroundRun { throw failure }.waitForSetupScript() }

    assertSame(failure, thrown)
  }

  @Test
  fun `a lost connection fails the wait and not the VFS refresh`() {
    withRestoredCachedProject("lost-connection") { restoredContext ->
      val failure = DriverCallException("Error on remote driver call", RuntimeException("The connection is lost"))
      val run = backgroundRun(testContext = restoredContext) {
        // The connection goes away between two polls.
        if (calls == 2) isConnected = false
        if (calls < 3) false else throw failure
      }

      val thrown = assertThrows(DriverCallException::class.java) { run.syncVfsAfterProjectFilesRestore() }

      assertSame(failure, thrown)
      assertEquals(emptyList<Int>(), callsBeforeVfsRefresh)
    }
  }

  @Test
  fun `a failed setup script fails the run`() {
    val failure = DriverIllegalStateException("The setup script failed: No such SDK")

    val thrown = assertThrows(DriverIllegalStateException::class.java) {
      backgroundRun { if (calls < 3) false else throw failure }.waitForSetupScript()
    }

    assertSame(failure, thrown)
  }

  @Test
  fun `only the first run on restored project files waits`() {
    withRestoredCachedProject("first-run") { restoredContext ->
      backgroundRun(testContext = restoredContext) { calls == 3 }.syncVfsAfterProjectFilesRestore()
      backgroundRun(testContext = restoredContext) { false }.syncVfsAfterProjectFilesRestore()

      assertEquals(3, calls)
      assertEquals(listOf(3), callsBeforeVfsRefresh)
    }
  }

  @Test
  fun `a run on a project outside the cache does not wait`() {
    withRestoredCachedProject("other-project") {
      backgroundRun { false }.syncVfsAfterProjectFilesRestore()

      assertEquals(0, calls)
      assertEquals(emptyList<Int>(), callsBeforeVfsRefresh)
    }
  }

  /** Runs [block] with a test context from the cache. The cache has restored its project files, and no IDE has used it yet. */
  @OptIn(ExperimentalPathApi::class)
  private fun withRestoredCachedProject(testCaseId: String, block: (IDETestContext) -> Unit) {
    withTestHomes("SetupScriptWaitTest", testCaseId) { cachedTestHome, _, _ ->
      val configuration = cachedProjectConfiguration(tempDir.resolve("project"))
      val cachedContext = createDummyTestContext("cached", cachedTestHome)
      TestContextCache.getOrCreate(configuration) { _, _ -> cachedContext }
      cachedContext.resolvedProjectHome.resolve("gradle.xml").writeText("left by the test before")

      val restoredContext = Starter.newTestContextFromCache(configuration)
      try {
        block(restoredContext)
      }
      finally {
        restoredContext.paths.testHome.deleteRecursively()
      }
    }
  }

  private fun backgroundRun(
    testContext: IDETestContext = createDummyTestContext("setup-script", tempDir.resolve("context")),
    setupCommands: CommandChain = CommandChain().syncRestoredProjectFiles(),
    commandLine: (IDERunContext) -> IDECommandLine = { IDECommandLine.OpenTestCaseProject(it.testContext) },
    hasSetupScriptFinished: () -> Boolean,
  ): BackgroundRun {
    val commandsRunner = object : CommandsRunner {
      override fun haveCommandsFinished(): Boolean = error("The wait must not include the test script")

      override fun hasSetupScriptFinished(): Boolean {
        calls++
        return hasSetupScriptFinished()
      }
    }
    val driver = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Driver::class.java)) { _, method, _ ->
      when (method.name) {
        "isConnected" -> isConnected
        "getProductVersion" -> ProductVersion("IU", false, 262, "262.1")
        "utility" -> commandsRunner
        "withWriteAction" -> callsBeforeVfsRefresh.add(calls)
        else -> error("Unexpected call: ${method.name}")
      }
    } as Driver
    val process = object : IDEHandle {
      override val id: String = "42"
      override val isAlive: Boolean = true
      override fun kill() {}
    }
    val runContext = IDERunContext(testContext,
                                   commandLine = commandLine,
                                   setupCommands = setupCommands)
    return BackgroundRun(CompletableDeferred<IDEStartResult>(), driver, process, runContext)
  }
}
