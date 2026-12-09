// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.EngineContext
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.testFramework.EngineCliContractTest
import com.intellij.platform.containerEngine.testFramework.FixtureCliLauncher
import com.intellij.platform.containerEngine.testFramework.TestAccessEnvironment
import com.intellij.platform.containerEngine.localEngineConnection
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** Runs the Podman connector and the Podman provider on the recorded output of Podman 6. */
class PodmanCliConnectorTest : EngineCliContractTest() {
  override val providerId: EngineProviderId = PODMAN_PROVIDER_ID
  override val defaultExecutable: String = "podman"
  override fun connector(launcher: EngineCliLauncher): EngineConnector = PodmanCliConnector(launcher)
  override fun provider(launcher: EngineCliLauncher): EngineProvider = PodmanEngineProvider(launcher)
  override val image: String = "docker.io/library/alpine:latest"
  override val runUserId: String = RUN_USER_ID
  override val exitedId: String = "04ca2da129a1636699de69b2a1733234d4eb33d216d1e2538584ac040fcd9faf"
  override val startStopId: String = "18a97849f75f3b2de8dc1223447850d9534315e22de1db679593f01ebcfdf653"
  override val emptyListFixture: String = "ps-all-connection-user"
  override val notRunningListFixture: String = "url-down-ps"
  override val notRunningInspectFixture: String = "url-down-inspect"
  override val unknownSelectorFixture: String = "connection-missing-ps"
  override val unknownSelector: String = "no-such-connection"
  override val unknownSelectorSummary: String = "System connection not found"
  override val missingContainerExitCode: Int = 125
  override val otherErrorExitCode: Int = 125
  override val fullParameters: Map<String, String> =
    PodmanConnectionParameters(executable = "/opt/podman", connection = "podman-machine-default").toMap()
  override val selectorKey: String = PodmanConnectionParameters.CONNECTION_KEY
  override fun parametersRoundTrip(parameters: Map<String, String>): Map<String, String> = PodmanConnectionParameters.of(parameters).toMap()

  @Test
  fun `exec with user, working directory and environment`() {
    val launcher = FixtureCliLauncher()
    val request = ContainerExecRequest(listOf("id"), user = "nobody", workingDirectory = "/tmp", environment = mapOf("A" to "1", "B" to "x y"))
    operations(launcher, PodmanConnectionParameters(executable = "/opt/podman", connection = "podman-machine-default-root").toMap())
      .run { runBlocking { exec(ContainerRef(PODMAN_PROVIDER_ID, RUN_USER_ID), request) } }
    assertEquals(
      listOf("/opt/podman", "--connection", "podman-machine-default-root",
             "exec", "-i", "-u", "nobody", "-w", "/tmp", "-e", "A=1", "-e", "B=x y", RUN_USER_ID, "id"),
      launcher.calls.single(),
    )
  }

  @Test
  fun `start and stop use the global arguments`() {
    val launcher = FixtureCliLauncher("start-stopped", "stop-running")
    val operations = operations(launcher, PodmanConnectionParameters(executable = "/opt/podman", connection = "podman-machine-default-root").toMap())
    success(runBlocking { operations.start(ContainerRef(PODMAN_PROVIDER_ID, startStopId)) })
    success(runBlocking { operations.stop(ContainerRef(PODMAN_PROVIDER_ID, startStopId)) })
    assertEquals(
      listOf(
        listOf("/opt/podman", "--connection", "podman-machine-default-root", "container", "start", startStopId),
        listOf("/opt/podman", "--connection", "podman-machine-default-root", "container", "stop", startStopId),
      ),
      launcher.calls,
    )
  }

  @Test
  fun `the tool default is the default system connection and runs the executable of the parameters`() {
    val launcher = FixtureCliLauncher("connection-list", "connection-list")
    val provider = PodmanEngineProvider(launcher)

    val parameters = PodmanConnectionParameters(executable = "/opt/podman").toMap()
    val custom = runBlocking { provider.toolDefaultContext(TestAccessEnvironment, parameters) }
    val default = runBlocking { provider.toolDefaultContext(TestAccessEnvironment, emptyMap()) }

    assertEquals("podman-machine-default-root", success(custom).value)
    assertEquals("podman-machine-default-root", success(default).value)
    assertEquals(
      listOf(
        listOf("/opt/podman", "system", "connection", "list", "--format", "json"),
        listOf("podman", "system", "connection", "list", "--format", "json"),
      ),
      launcher.calls,
    )
  }

  @Test
  fun `the tool default of the native engine is a success without a context`() {
    val provider = PodmanEngineProvider(FixtureCliLauncher("ps-all-connection-user"))
    val result = runBlocking { provider.toolDefaultContext(TestAccessEnvironment, emptyMap()) }
    assertEquals(null, success(result).value)
  }

  @Test
  fun `the tool default of a list without a default system connection is a missing prerequisite`() {
    val output = EngineCliOutput(0, """[{"Name":"podman-machine-default"}]""".encodeToByteArray(), "")
    val launcher = FixtureCliLauncher().apply { runResult = EngineResult.Success(output) }

    val result = runBlocking { PodmanEngineProvider(launcher).toolDefaultContext(TestAccessEnvironment, emptyMap()) }

    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
    assertEquals("The Podman CLI did not report its current system connection.", missing.reason)
  }

  @Test
  fun `a system connection without the default field is not the default of the tool`() {
    val output = EngineCliOutput(0, """[{"Name":"podman-machine-default"}]""".encodeToByteArray(), "")
    assertEquals(listOf(PodmanSystemConnection("podman-machine-default")), success(PodmanCli.parseConnections(output)).value)
  }

  @Test
  fun `connection parameters hold the system connection and the executable and treat a blank value as absent`() {
    val provider = PodmanEngineProvider()
    assertEquals(
      PodmanConnectionParameters(executable = "/opt/podman", connection = "machine").toMap(),
      provider.connectionParameters("machine", "/opt/podman"),
    )
    assertEquals(PodmanConnectionParameters(connection = "machine").toMap(), provider.connectionParameters("machine", " "))
    assertEquals(PodmanConnectionParameters(executable = "/opt/podman").toMap(), provider.connectionParameters(" ", "/opt/podman"))
    assertEquals(emptyMap<String, String>(), provider.connectionParameters(null, ""))
  }

  @Test
  fun `the context list has the name, the URI and the default mark of each system connection`() {
    val launcher = FixtureCliLauncher("connection-list")
    val parameters = PodmanConnectionParameters(executable = "/opt/podman").toMap()
    val contexts = success(runBlocking { PodmanEngineProvider(launcher).listContexts(TestAccessEnvironment, parameters) }).value
    assertEquals(listOf("/opt/podman", "system", "connection", "list", "--format", "json"), launcher.calls.single())
    assertEquals(
      listOf(
        EngineContext("podman-machine-default", "ssh://core@127.0.0.1:53786/run/user/502/podman/podman.sock", isCurrent = false),
        EngineContext("podman-machine-default-root", "ssh://root@127.0.0.1:53786/run/podman/podman.sock", isCurrent = true),
      ),
      contexts,
    )
  }

  @Test
  fun `the context list without a system connection is empty`() {
    val provider = PodmanEngineProvider(FixtureCliLauncher("ps-all-connection-user"))
    val contexts = success(runBlocking { provider.listContexts(TestAccessEnvironment, emptyMap()) })
    assertEquals(emptyList<EngineContext>(), contexts.value)
  }

  @Test
  fun `the local connection of Podman has the name, the key and the parameters of its system connection`() {
    val provider = PodmanEngineProvider()
    val connection = localEngineConnection(provider, "machine", null)
    assertEquals(PODMAN_PROVIDER_ID, connection.providerId)
    assertEquals(LocalEelDescriptor, connection.accessEnvironment)
    assertEquals(PodmanConnectionParameters(connection = "machine").toMap(), connection.parameters)
    assertEquals(provider.displayName, localEngineConnection(provider, null, null).name)
    assertEquals("Podman · machine", connection.name)
    assertEquals("local-machine", EngineConnectionKeys.of(LocalEelDescriptor, "machine")?.value)
    assertEquals("local", EngineConnectionKeys.of(LocalEelDescriptor, null)?.value)
  }

  companion object {
    private const val RUN_USER_ID = "8f78c0619a792325badfac3a268320079d09f5a4da01d4a3644a5f97ce83eb5d"
  }
}
