package com.intellij.ide.starter.driver.reused

import com.intellij.driver.client.Driver
import com.intellij.driver.model.ProductVersion
import com.intellij.driver.sdk.Project
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.reused.recovery.IdeStateRecovery
import com.intellij.ide.starter.driver.reused.recovery.ReusedSessionBaseline
import com.intellij.ide.starter.driver.reused.recovery.cachedTestContextOf
import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.runner.IDECommandLine
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.testContextCache.CachedProjectConfiguration
import com.intellij.ide.starter.testContextCache.createDummyTestContext
import com.intellij.tools.ide.performanceTesting.commands.SdkObject
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Verifies that a failure of [ReusedSessionStrategy.waitUntilReady] closes the IDE, and that a restart in a test calls it.
 * It also verifies which IDE gets the after-callbacks when a test restarts the IDE.
 *
 * [ReusedModeRestartBeforeEachTest] verifies the calls on the first start and on the restart of recovery.
 */
class WaitUntilReadyTest {
  @Test
  fun `a failure on the first start closes the IDE`() {
    FailingReadinessStrategy.startedRun = null

    val summary = executeReusedIdeRecoveryScenario(FailingReadinessScenario::class.java)

    assertEquals(1, summary.testsFailedCount)
    assertEquals(NOT_READY, summary.failures.single().exception.message)
    assertFalse(checkNotNull(FailingReadinessStrategy.startedRun).process.isAlive)
  }

  @Test
  fun `a failed setup script fails the first start with its reason`() {
    val summary = executeReusedIdeRecoveryScenario(FailingSetupScriptScenario::class.java)

    val failure = summary.failures.single().exception
    val messages = generateSequence(failure) { it.cause }.map { it.message.orEmpty() }
    assertTrue(messages.any { "Failed to find SdkType: $UNKNOWN_SDK_TYPE" in it }, failure::stackTraceToString)
  }

  @Test
  fun `a restart in a test waits for the project before the IDE-side beforeAll`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy()
    val session = session(strategy, tempDir)

    session.restartInTest(extensionContext) { strategy.events += "close:${process.id}" }

    assertEquals(
      listOf("close:old", "openProject:new", "waitUntilReady:new", "beforeAllOnIde:new", "beforeEachOnIde:new"),
      strategy.events,
    )
  }

  @Test
  fun `a failure on a restart in a test closes the new IDE`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy(isReady = false)
    val session = session(strategy, tempDir)

    val failure = assertThrows(IllegalStateException::class.java) {
      session.restartInTest(extensionContext) { strategy.events += "close:${process.id}" }
    }

    assertEquals(NOT_READY, failure.message)
    assertEquals(listOf("close:old", "openProject:new", "waitUntilReady:new", "closeIde:new"), strategy.events)
    assertEquals("new", session.currentRun.process.id)
  }

  @Test
  fun `an IDE that did not get ready on a restart in a test gets no after-callback`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy(isReady = false)
    val session = session(strategy, tempDir)
    session.beforeTestOnIde(extensionContext)

    assertThrows(IllegalStateException::class.java) { session.restartInTest(extensionContext) {} }

    assertNoAfterCallback(session, strategy)
  }

  @Test
  fun `an IDE that a failed restart closed gets no after-callback`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy()
    val session = session(strategy, tempDir)
    session.beforeTestOnIde(extensionContext)

    assertThrows(IllegalStateException::class.java) {
      session.restartInTest(extensionContext) {
        process.kill()
        error("The start failed")
      }
    }

    assertEquals("old", session.currentRun.process.id)
    assertNoAfterCallback(session, strategy)
  }

  @Test
  fun `the IDE of a recovery gets the context of the next test`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy(isReady = false)
    val session = session(strategy, tempDir)
    session.beforeTestOnIde(extensionContext)
    session.markRecoveryNeeded()
    session.currentRun.process.kill()
    val nextTest = unusedProxy<ExtensionContext>()

    assertThrows(IllegalStateException::class.java) { session.recoverForNextTest(nextTest) }

    assertEquals(2, strategy.startContexts.size)
    strategy.startContexts.forEach { assertSame(nextTest, it) }
  }

  @Test
  fun `an IDE that a failed recovery closed gets no after-callback`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy(isReady = false)
    val session = session(strategy, tempDir)
    session.beforeTestOnIde(extensionContext)
    session.afterTestOnIde(extensionContext)
    session.markRecoveryNeeded()
    session.currentRun.process.kill()

    assertThrows(IllegalStateException::class.java) { session.recoverForNextTest(extensionContext) }

    assertEquals("old", session.currentRun.process.id)
    assertNoAfterCallback(session, strategy)
  }

  @Test
  fun `the new IDE of a restart in a test gets the after-callbacks`(@TempDir tempDir: Path) {
    val strategy = RecordingStrategy()
    val session = session(strategy, tempDir)
    session.beforeTestOnIde(extensionContext)
    session.restartInTest(extensionContext) {}
    strategy.events.clear()

    session.afterTestOnIde(extensionContext)
    session.afterAllOnIde(extensionContext)

    assertEquals(listOf("afterEachOnIde:new", "afterAllOnIde:new"), strategy.events)
  }

  private fun assertNoAfterCallback(session: ReusedIdeSession, strategy: RecordingStrategy) {
    strategy.events.clear()
    session.afterTestOnIde(extensionContext)
    session.afterAllOnIde(extensionContext)
    assertEquals(emptyList<String>(), strategy.events)
  }

  /** The IDE is headless, so the wait for the project opens it through the Driver. The fake Driver records this open. */
  private fun session(strategy: RecordingStrategy, tempDir: Path): ReusedIdeSession {
    val testContext = createDummyTestContext("wait-until-ready", tempDir)
    testContext.ide.vmOptions.inHeadlessMode()
    val recovery = IdeStateRecovery(
      strategy, testContext, runTimeout = 1.minutes, baseline = ReusedSessionBaseline(cachedTestContextOf(testContext)),
    )
    return ReusedIdeSession(strategy, recovery, backgroundRun("old", testContext, unusedProxy()))
  }
}

@ReusedRun(sessionStrategy = FailingReadinessStrategy::class)
@Disabled("Executed only through WaitUntilReadyTest")
class FailingReadinessScenario {
  companion object {
    @ReusedProject
    private val project: CachedProjectConfiguration = cachedProjectConfiguration(Files.createTempDirectory("reused-not-ready-project"))
  }

  @Test
  fun `the test does not run`() {
  }
}

@ReusedRun
@Disabled("Executed only through WaitUntilReadyTest")
class FailingSetupScriptScenario {
  companion object {
    @ReusedProject
    private val project: CachedProjectConfiguration =
      cachedProjectConfiguration(Files.createTempDirectory("reused-failed-setup-project")).let {
        CachedProjectConfiguration(it.testCase.copy(sdk = SdkObject("sdk", UNKNOWN_SDK_TYPE, Path.of("no-such-sdk"))), it.setup)
      }
  }

  @Test
  fun `the test does not run`() {
  }
}

internal class FailingReadinessStrategy : ReusedSessionStrategy {
  override fun waitUntilReady(context: ExtensionContext, bgRun: BackgroundRun) {
    startedRun = bgRun
    error(NOT_READY)
  }

  companion object {
    var startedRun: BackgroundRun? = null
  }
}

private class RecordingStrategy(private val isReady: Boolean = true) : ReusedSessionStrategy {
  val events = mutableListOf<String>()

  /** The contexts of [startIde] and [waitUntilReady]. */
  val startContexts = mutableListOf<ExtensionContext>()

  override fun startIde(
    context: ExtensionContext,
    testContext: IDETestContext,
    ideRunTimeout: Duration,
    launchName: String,
  ): BackgroundRun {
    startContexts += context
    return backgroundRun("new", testContext, IdleIdeDriver { events += "openProject:new" }.proxy)
  }

  override fun waitUntilReady(context: ExtensionContext, bgRun: BackgroundRun) {
    startContexts += context
    events += "waitUntilReady:${bgRun.process.id}"
    check(isReady) { NOT_READY }
  }

  override fun closeIde(bgRun: BackgroundRun) {
    events += "closeIde:${bgRun.process.id}"
  }

  override fun beforeAllOnIde(context: ExtensionContext, bgRun: BackgroundRun) {
    events += "beforeAllOnIde:${bgRun.process.id}"
  }

  override fun beforeEachOnIde(context: ExtensionContext, bgRun: BackgroundRun) {
    events += "beforeEachOnIde:${bgRun.process.id}"
  }

  override fun afterEachOnIde(context: ExtensionContext, bgRun: BackgroundRun) {
    events += "afterEachOnIde:${bgRun.process.id}"
  }

  override fun afterAllOnIde(context: ExtensionContext, bgRun: BackgroundRun) {
    events += "afterAllOnIde:${bgRun.process.id}"
  }
}

private val extensionContext: ExtensionContext = unusedProxy()

private fun backgroundRun(processId: String, testContext: IDETestContext, driver: Driver): BackgroundRun {
  val process = object : IDEHandle {
    override val id: String = processId
    override var isAlive: Boolean = true
    override fun kill() {
      isAlive = false
    }
  }
  val runContext = IDERunContext(testContext, commandLine = { IDECommandLine.StartIdeWithoutProject })
  return BackgroundRun(CompletableDeferred(), driver, process, runContext)
}

/** A [Driver] of an IDE without startup work. The IDE has no open project until `openOrImport`, which calls [onProjectOpen]. */
private class IdleIdeDriver(private val onProjectOpen: () -> Unit) {
  private var projectPath: String? = null
  private val project = remote(Project::class.java) as Project

  val proxy: Driver = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Driver::class.java)) { self, method, args ->
    @Suppress("UNCHECKED_CAST")
    when (method.name) {
      "isConnected" -> true
      "isRemDevMode" -> false
      "getProductVersion" -> ProductVersion("IU", false, 262, "262.1")
      "utility", "service" -> remote((args.first() as KClass<*>).java)
      "withContext" -> (args[2] as Driver.() -> Any?)(self as Driver)
      "hashCode" -> System.identityHashCode(self)
      "equals" -> self === args.single()
      "toString" -> "IdleIdeDriver"
      else -> error("Unexpected call: ${method.name}")
    }
  } as Driver

  private fun remote(clazz: Class<*>): Any =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(clazz)) { _, method, args ->
      when (method.name) {
        "openOrImport" -> {
          projectPath = args.first() as String
          onProjectOpen()
          project
        }
        "getOpenProjects" -> if (projectPath == null) emptyArray() else arrayOf(project)
        "getBasePath" -> projectPath
        "isOpen", "isInitialized", "hasSetupScriptFinished", "isProjectLoaded" -> true
        "toString" -> clazz.simpleName
        else -> when (method.returnType) {
          Void.TYPE -> null
          Boolean::class.java -> false
          Int::class.java -> 0
          else -> remote(method.returnType)
        }
      }
    }
}

private inline fun <reified T> unusedProxy(): T =
  Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
    error("Unexpected call: ${method.name}")
  } as T

private const val UNKNOWN_SDK_TYPE = "NoSuchSdkType"
private const val NOT_READY = "The IDE of the test is not ready"
