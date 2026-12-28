package com.intellij.ide.starter.driver

import com.intellij.driver.client.Driver
import com.intellij.driver.client.impl.DriverCallException
import com.intellij.driver.model.DriverIllegalStateException
import com.intellij.driver.model.ProductVersion
import com.intellij.driver.sdk.Project
import com.intellij.driver.sdk.ProjectManager
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.engine.CommandsRunner
import com.intellij.ide.starter.driver.engine.waitForSetupScript
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.runner.IDECommandLine
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.testContextCache.createDummyTestContext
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

class SetupScriptWaitTest {
  @TempDir
  lateinit var tempDir: Path

  private var calls = 0
  private var isConnected = true
  private var openProjects = emptyArray<Project>()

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
  fun `a run on project files that no cache restored does not wait`() {
    backgroundRun(setupCommands = CommandChain().addCommand("%setupSDK")) { false }.waitForSetupScript()

    assertEquals(0, calls)
  }

  @Test
  fun `a run without a project does not wait`() {
    backgroundRun(commandLine = { IDECommandLine.StartIdeWithoutProject }) { false }.waitForSetupScript()

    assertEquals(0, calls)
  }

  @Test
  fun `a run that opened its project after the start waits`() {
    openProjects = arrayOf(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { _, _, _ -> null } as Project)

    backgroundRun(commandLine = { IDECommandLine.StartIdeWithoutProject }) { true }.waitForSetupScript()

    assertEquals(1, calls)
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
  fun `a failed setup script fails the run`() {
    val failure = DriverIllegalStateException("The setup script failed: No such SDK")

    val thrown = assertThrows(DriverIllegalStateException::class.java) {
      backgroundRun { if (calls < 3) false else throw failure }.waitForSetupScript()
    }

    assertSame(failure, thrown)
  }

  private fun backgroundRun(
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
    val projectManager = object : ProjectManager {
      override fun getOpenProjects(): Array<Project> = openProjects
      override fun getDefaultProject(): Project = error("Unexpected call")
    }
    val driver = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Driver::class.java)) { _, method, _ ->
      when (method.name) {
        "isConnected" -> isConnected
        "getProductVersion" -> ProductVersion("IU", false, 262, "262.1")
        "utility" -> commandsRunner
        "service" -> projectManager
        else -> error("Unexpected call: ${method.name}")
      }
    } as Driver
    val process = object : IDEHandle {
      override val id: String = "42"
      override val isAlive: Boolean = true
      override fun kill() {}
    }
    val runContext = IDERunContext(createDummyTestContext("setup-script", tempDir.resolve("context")),
                                   commandLine = commandLine,
                                   setupCommands = setupCommands)
    return BackgroundRun(CompletableDeferred<IDEStartResult>(), driver, process, runContext)
  }
}
