// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.testFramework

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.firstConnectorOperations
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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

  /** The stem of a list output without rows. */
  protected abstract val emptyListFixture: String

  /** The stem of a list output of an engine that does not run. */
  protected abstract val notRunningListFixture: String

  /** The stem of an inspect output of an engine that does not run. */
  protected abstract val notRunningInspectFixture: String

  /** The stem of an output for an unknown selector, for example a Docker context or a Podman system connection. */
  protected abstract val unknownSelectorFixture: String

  /** The name of the unknown selector in [unknownSelectorFixture]. */
  protected abstract val unknownSelector: String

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
  // region The provider

  @Test
  fun `discovery without the executable gives the missing prerequisite of the launcher`() {
    val launcher = FixtureCliLauncher().apply { absentExecutable = true }
    val result = runBlocking { provider(launcher).discover(TestAccessEnvironment) }
    assertEquals("no $defaultExecutable", assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result).reason)
  }

  @Test
  fun `discovery gives the result of a tool that did not answer`() {
    val timeout = EngineResult.MissingPrerequisite("$defaultExecutable did not answer")
    val launcher = FixtureCliLauncher().apply { runResult = timeout }
    assertSame(timeout, runBlocking { provider(launcher).discover(TestAccessEnvironment) })
  }

  @Test
  fun `discovery of a failing tool is a failure with the exit code and stderr`() {
    val result = runBlocking { provider(FixtureCliLauncher("exec-exited")).discover(TestAccessEnvironment) }
    val failure = assertInstanceOf(EngineResult.Failure::class.java, result)
    assertEquals(otherErrorExitCode, failure.exitCode)
    assertEquals(FixtureCliLauncher.fixture("exec-exited").stderr, failure.stderr)
  }

  @Test
  fun `discovery of malformed output is a failure`() {
    val result = runBlocking { provider(FixtureCliLauncher("version-server")).discover(TestAccessEnvironment) }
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

  // endregion

  protected fun operations(launcher: EngineCliLauncher, parameters: Map<String, String> = emptyMap()): ContainerOperations =
    checkNotNull(runBlocking { connector(launcher).operations(connection(parameters = parameters)) })

  protected fun connection(providerId: EngineProviderId = this.providerId, parameters: Map<String, String> = emptyMap()): EngineConnection =
    EngineConnection(EngineConnectionId("test"), "test", providerId, TestAccessEnvironment, parameters)

  protected fun <T> success(result: EngineResult<T>): EngineResult.Success<T> {
    @Suppress("UNCHECKED_CAST")
    return assertInstanceOf(EngineResult.Success::class.java, result) as EngineResult.Success<T>
  }

  private fun list(stem: String) = operations(FixtureCliLauncher(stem)).run { runBlocking { list() } }

  private fun inspect(stem: String, containerId: String) =
    operations(FixtureCliLauncher(stem)).run { runBlocking { inspect(ContainerRef(providerId, containerId)) } }
}
