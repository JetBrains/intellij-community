// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.testFramework

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.ENGINE_CLI_STOP_TIMEOUT
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.firstConnectorOperations
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * The contract that the CLI connector and the provider of each engine pass on the recorded output of the engine CLI.
 *
 * The recorded containers are the same for each engine: five containers with the prefix `ijpl-263058-`, and one of them exited.
 * A subclass gives the engine-specific values. It also tests the global arguments of its engine.
 */
abstract class EngineCliContractTest {
  protected abstract val providerId: EngineProviderId

  /** The executable for a connection without an executable parameter. */
  protected abstract val defaultExecutable: String

  protected abstract fun connector(launcher: EngineCliLauncher): EngineConnector

  protected abstract fun provider(launcher: EngineCliLauncher): EngineProvider

  /** The image of each recorded container. */
  protected abstract val image: String

  /** The full ID of the running container `ijpl-263058-run-user`. */
  protected abstract val runUserId: String

  /** The full ID of the exited container `ijpl-263058-exited`. */
  protected abstract val exitedId: String

  /** The full ID of the container `ijpl-263058-startstop-*` of the start and stop fixtures. */
  protected abstract val startStopId: String

  /** The stem of a list output without rows. */
  protected abstract val emptyListFixture: String

  /** The stem of a list output of an engine that does not run. */
  protected abstract val notRunningListFixture: String

  /** The stem of an inspect output of an engine that does not run. */
  protected abstract val notRunningInspectFixture: String

  /** The stem of an output for an unknown selector, for example a Docker context or a Podman system connection. */
  protected abstract val unknownSelectorFixture: String

  /** The short cause of the unknown selector, for example "Context not found". */
  protected abstract val unknownSelectorSummary: String

  /** The name of the unknown selector in [unknownSelectorFixture]. */
  protected abstract val unknownSelector: String

  /** The exit code of `container start` and `container stop` for an absent container. */
  protected abstract val missingContainerExitCode: Int

  /** The exit code of `exec` in an exited container or with an unknown user. */
  protected abstract val otherErrorExitCode: Int

  /** Connection parameters with each value set. */
  protected abstract val fullParameters: Map<String, String>

  /** The parameter key of the selector. */
  protected abstract val selectorKey: String

  /** Reads [parameters] into the typed form of the engine and writes them back to the map form. */
  protected abstract fun parametersRoundTrip(parameters: Map<String, String>): Map<String, String>

  // region The list

  @Test
  fun `list has all containers with full IDs`() {
    val launcher = FixtureCliLauncher("ps-all")
    val containers = success(operations(launcher).run { runBlocking { list() } }).value
    assertEquals(listOf(defaultExecutable, "ps", "-a", "--no-trunc", "--format", "json"), launcher.calls.single())
    assertEquals(5, containers.size)
    assertTrue(containers.all { it.ref.providerId == providerId && it.ref.nativeKey.length == 64 })
    assertTrue(containers.all { it.image == image })
    val exited = containers.single { it.state == ContainerState.NOT_RUNNING }
    assertEquals("ijpl-263058-exited", exited.name)
    assertEquals(exitedId, exited.ref.nativeKey)
  }

  @Test
  fun `list without rows is an empty success`() {
    assertEquals(emptyList<Any>(), success(list(emptyListFixture)).value)
  }

  @Test
  fun `list of an engine that does not run is a missing prerequisite`() {
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, list(notRunningListFixture))
  }

  @Test
  fun `list of an unknown selector is a missing prerequisite`() {
    val result = list(unknownSelectorFixture)
    assertTrue(assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result).reason.contains(unknownSelector))
  }

  @Test
  fun `malformed list output is a failure`() {
    assertEquals(0, assertInstanceOf(EngineResult.Failure::class.java, list("version-server")).exitCode)
  }

  @Test
  fun `other errors are failures with the exit code and stderr`() {
    for (stem in listOf("exec-exited", "exec-missing-user")) {
      val failure = assertInstanceOf(EngineResult.Failure::class.java, list(stem))
      assertEquals(otherErrorExitCode, failure.exitCode)
      assertEquals(FixtureCliLauncher.fixture(stem).stderr, failure.stderr)
    }
  }

  @Test
  fun `an engine that does not run gives the call with the command, the exit code and the stderr`() {
    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, list(notRunningListFixture))
    val recorded = FixtureCliLauncher.fixture(notRunningListFixture)
    val call = checkNotNull(missing.call)
    assertEquals("$defaultExecutable ps -a --no-trunc --format json", call.commandLine)
    assertEquals(recorded.exitCode, call.exitCode)
    assertEquals(recorded.stderr, call.output)
    assertEquals("Engine not running", missing.summary)
  }

  @Test
  fun `an unknown selector gives its own short cause and the call`() {
    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, list(unknownSelectorFixture))
    assertEquals(unknownSelectorSummary, missing.summary)
    assertEquals(FixtureCliLauncher.fixture(unknownSelectorFixture).stderr, checkNotNull(missing.call).output)
  }

  @Test
  fun `a failure with an exit code that no rule knows has the kind exit code and the call`() {
    val failure = assertInstanceOf(EngineResult.Failure::class.java, list("exec-exited"))
    val recorded = FixtureCliLauncher.fixture("exec-exited")
    assertEquals(EngineResult.Failure.Kind.EXIT_CODE, failure.kind)
    assertEquals(recorded.exitCode, checkNotNull(failure.call).exitCode)
    assertEquals(recorded.stderr, failure.call?.output)
    assertEquals("$defaultExecutable ps -a --no-trunc --format json", failure.call?.commandLine)
  }

  @Test
  fun `output that the parser cannot read has the kind unreadable output and the parser message with the start of the output`() {
    val failure = assertInstanceOf(EngineResult.Failure::class.java, list("version-server"))
    val call = checkNotNull(failure.call)
    assertEquals(EngineResult.Failure.Kind.UNREADABLE_OUTPUT, failure.kind)
    assertEquals(0, call.exitCode)
    assertTrue(call.output.endsWith(FixtureCliLauncher.fixture("version-server").stdout.decodeToString().trim()), call.output)
    assertTrue(call.output.lines().size >= 2, call.output)
  }

  // endregion
  // region The inspect operation

  @Test
  fun `inspect of a running container`() {
    val launcher = FixtureCliLauncher("inspect-run-user")
    val snapshot = success(operations(launcher).run { runBlocking { inspect(ContainerRef(providerId, runUserId)) } }).value
    assertEquals(listOf(defaultExecutable, "container", "inspect", runUserId), launcher.calls.single())
    assertEquals(runUserId, snapshot.ref.nativeKey)
    assertEquals("ijpl-263058-run-user", snapshot.name)
    assertEquals(ContainerState.RUNNING, snapshot.state)
    assertEquals(image, snapshot.image)
  }

  @Test
  fun `inspect of an exited container`() {
    val snapshot = success(inspect("inspect-exited", exitedId)).value
    assertEquals(exitedId, snapshot.ref.nativeKey)
    assertEquals(ContainerState.NOT_RUNNING, snapshot.state)
  }

  @Test
  fun `inspect of an unknown container is a missing container`() {
    assertSame(EngineResult.MissingContainer, inspect("container-inspect-missing", "no-such-container"))
    assertSame(EngineResult.MissingContainer, inspect("inspect-missing", "no-such-container"))
  }

  @Test
  fun `inspect of an engine that does not run is a missing prerequisite`() {
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, inspect(notRunningInspectFixture, "no-such-container"))
  }

  // endregion
  // region The exec operation

  @Test
  fun `exec starts one process without a TTY`() {
    val launcher = FixtureCliLauncher()
    val request = ContainerExecRequest(listOf("sh", "-c", "echo ok"), user = null, workingDirectory = null, environment = emptyMap())
    val result = operations(launcher).run { runBlocking { exec(ContainerRef(providerId, runUserId), request) } }
    assertSame(FixtureCliLauncher.fakeProcess, success(result).value)
    assertEquals(listOf(defaultExecutable, "exec", "-i", runUserId, "sh", "-c", "echo ok"), launcher.calls.single())
  }

  @Test
  fun `exec returns the result of the launcher and starts no second process`() {
    val launcher = FixtureCliLauncher()
    val missing = EngineResult.MissingPrerequisite("no $defaultExecutable")
    launcher.startResult = missing
    val request = ContainerExecRequest(listOf("/no/such/binary"), user = null, workingDirectory = null, environment = emptyMap())
    val result = operations(launcher).run { runBlocking { exec(ContainerRef(providerId, runUserId), request) } }
    assertSame(missing, result)
    assertEquals(1, launcher.calls.size)
  }

  // endregion
  // region The start and stop operations

  @Test
  fun `start of a stopped container runs one start with the full ID and the default time limit`() {
    val launcher = FixtureCliLauncher("start-stopped")
    assertSame(Unit, success(operations(launcher).run { runBlocking { start(ContainerRef(providerId, startStopId)) } }).value)
    assertEquals(listOf(defaultExecutable, "container", "start", startStopId), launcher.calls.single())
    assertEquals(emptyList<Any>(), launcher.timeouts)
  }

  @Test
  fun `start of a running container is a success`() {
    success(start("start-running", startStopId))
  }

  @Test
  fun `stop of a running container runs one stop with the full ID and the stop time limit`() {
    val launcher = FixtureCliLauncher("stop-running")
    success(operations(launcher).run { runBlocking { stop(ContainerRef(providerId, startStopId)) } })
    assertEquals(listOf(defaultExecutable, "container", "stop", startStopId), launcher.calls.single())
    assertEquals(listOf(ENGINE_CLI_STOP_TIMEOUT), launcher.timeouts)
  }

  @Test
  fun `the stop time limit is longer than the default grace period of the engine`() {
    assertTrue(ENGINE_CLI_STOP_TIMEOUT > 10.seconds, "$ENGINE_CLI_STOP_TIMEOUT")
  }

  @Test
  fun `stop of a stopped container is a success`() {
    success(stop("stop-stopped", startStopId))
  }

  @Test
  fun `start and stop of an unknown container are a missing container`() {
    for (stem in listOf("start-missing", "stop-missing")) {
      assertEquals(missingContainerExitCode, FixtureCliLauncher.fixture(stem).exitCode, stem)
    }
    assertSame(EngineResult.MissingContainer, start("start-missing", "no-such-container"))
    assertSame(EngineResult.MissingContainer, stop("stop-missing", "no-such-container"))
  }

  @Test
  fun `start and stop of an engine that does not run are a missing prerequisite`() {
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, start(notRunningListFixture, startStopId))
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, stop(notRunningListFixture, startStopId))
    val unknown = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, stop(unknownSelectorFixture, startStopId))
    assertTrue(unknown.reason.contains(unknownSelector))
  }

  @Test
  fun `other errors of start and stop are failures with the exit code and stderr`() {
    for (result in listOf(start("exec-exited", startStopId), stop("exec-exited", startStopId))) {
      val failure = assertInstanceOf(EngineResult.Failure::class.java, result)
      assertEquals(otherErrorExitCode, failure.exitCode)
      assertEquals(FixtureCliLauncher.fixture("exec-exited").stderr, failure.stderr)
    }
  }

  @Test
  fun `a stop that does not end in the time limit gives the result of the launcher`() {
    val timeout = EngineResult.MissingPrerequisite("$defaultExecutable did not answer")
    val launcher = FixtureCliLauncher().apply { runResult = timeout }
    assertSame(timeout, operations(launcher).run { runBlocking { stop(ContainerRef(providerId, startStopId)) } })
    assertEquals(1, launcher.calls.size)
  }

  // endregion
  // region The provider

  @Test
  fun `the context list without the executable gives the missing prerequisite of the launcher`() {
    val launcher = FixtureCliLauncher().apply { absentExecutable = true }
    val result = runBlocking { provider(launcher).listContexts(TestAccessEnvironment, emptyMap()) }
    assertEquals("no $defaultExecutable", assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result).reason)
  }

  @Test
  fun `the context list gives the result of a tool that did not answer`() {
    val timeout = EngineResult.MissingPrerequisite("$defaultExecutable did not answer")
    val launcher = FixtureCliLauncher().apply { runResult = timeout }
    assertSame(timeout, runBlocking { provider(launcher).listContexts(TestAccessEnvironment, emptyMap()) })
  }

  @Test
  fun `the context list of a failing tool is a failure with the exit code and stderr`() {
    val result = runBlocking { provider(FixtureCliLauncher("exec-exited")).listContexts(TestAccessEnvironment, emptyMap()) }
    val failure = assertInstanceOf(EngineResult.Failure::class.java, result)
    assertEquals(otherErrorExitCode, failure.exitCode)
    assertEquals(FixtureCliLauncher.fixture("exec-exited").stderr, failure.stderr)
  }

  @Test
  fun `the context list of malformed output is a failure`() {
    val result = runBlocking { provider(FixtureCliLauncher("version-server")).listContexts(TestAccessEnvironment, emptyMap()) }
    assertEquals(0, assertInstanceOf(EngineResult.Failure::class.java, result).exitCode)
  }

  @Test
  fun `the provider takes the first connector that serves the connection`() {
    val provider = provider(FixtureCliLauncher())
    val connector = connector(FixtureCliLauncher())
    success(runBlocking { provider.firstConnectorOperations(connection(), { "none" }, listOf(connector)) })
    val missing = runBlocking { provider.firstConnectorOperations(connection(), { "none" }, emptyList()) }
    assertEquals("none", assertInstanceOf(EngineResult.MissingPrerequisite::class.java, missing).reason)
  }

  @Test
  fun `the connector does not serve another provider`() {
    assertNull(runBlocking { connector(FixtureCliLauncher()).operations(connection(EngineProviderId("another-engine"))) })
  }

  @Test
  fun `connection parameters survive the map form`() {
    assertEquals(fullParameters, parametersRoundTrip(fullParameters))
    assertEquals(emptyMap<String, String>(), parametersRoundTrip(mapOf(selectorKey to " ")))
  }

  @Test
  fun `the parameters of a context hold only the context, and a blank value is absent`() {
    val provider = provider(FixtureCliLauncher())
    assertEquals(mapOf(selectorKey to "context"), provider.connectionParameters("context", null))
    assertEquals(mapOf(selectorKey to "context"), provider.connectionParameters("context", " "))
    assertEquals(emptyMap<String, String>(), provider.connectionParameters(null, null))
    assertEquals(emptyMap<String, String>(), provider.connectionParameters(" ", ""))
  }

  @Test
  fun `the tool default of an absent tool is the missing prerequisite with the absent executable`() {
    val launcher = FixtureCliLauncher().apply { absentExecutable = true }
    val result = runBlocking { provider(launcher).toolDefaultContext(TestAccessEnvironment, emptyMap()) }
    assertTrue(assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result).isExecutableAbsent)
  }

  @Test
  fun `the tool default of a tool that did not answer is the result of the launcher`() {
    val timeout = EngineResult.MissingPrerequisite("$defaultExecutable did not answer")
    val launcher = FixtureCliLauncher().apply { runResult = timeout }
    assertSame(timeout, runBlocking { provider(launcher).toolDefaultContext(TestAccessEnvironment, emptyMap()) })
    assertFalse(timeout.isExecutableAbsent)
  }

  // endregion

  protected fun operations(launcher: EngineCliLauncher, parameters: Map<String, String> = emptyMap()): ContainerOperations =
    checkNotNull(runBlocking { connector(launcher).operations(connection(parameters = parameters)) })

  protected fun connection(providerId: EngineProviderId = this.providerId, parameters: Map<String, String> = emptyMap()): EngineConnection =
    EngineConnection("test", providerId, TestAccessEnvironment, parameters)

  protected fun <T> success(result: EngineResult<T>): EngineResult.Success<T> {
    @Suppress("UNCHECKED_CAST")
    return assertInstanceOf(EngineResult.Success::class.java, result) as EngineResult.Success<T>
  }

  private fun list(stem: String) = operations(FixtureCliLauncher(stem)).run { runBlocking { list() } }

  private fun start(stem: String, containerId: String) =
    operations(FixtureCliLauncher(stem)).run { runBlocking { start(ContainerRef(providerId, containerId)) } }

  private fun stop(stem: String, containerId: String) =
    operations(FixtureCliLauncher(stem)).run { runBlocking { stop(ContainerRef(providerId, containerId)) } }

  private fun inspect(stem: String, containerId: String) =
    operations(FixtureCliLauncher(stem)).run { runBlocking { inspect(ContainerRef(providerId, containerId)) } }
}
