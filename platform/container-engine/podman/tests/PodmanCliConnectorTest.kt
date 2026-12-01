// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.testFramework.EngineCliContractTest
import com.intellij.platform.containerEngine.testFramework.FixtureCliLauncher
import com.intellij.platform.containerEngine.testFramework.TestAccessEnvironment
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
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
  override val emptyListFixture: String = "ps-all-connection-user"
  override val notRunningListFixture: String = "url-down-ps"
  override val notRunningInspectFixture: String = "url-down-inspect"
  override val unknownSelectorFixture: String = "connection-missing-ps"
  override val unknownSelector: String = "no-such-connection"
  override val otherErrorExitCode: Int = 125
  override val fullParameters: Map<String, String> =
    PodmanConnectionParameters(executable = "/opt/podman", connection = "podman-machine-default").toMap()
  override val selectorKey: String = PodmanConnectionParameters.CONNECTION_KEY
  override fun parametersRoundTrip(parameters: Map<String, String>): Map<String, String> = PodmanConnectionParameters.of(parameters).toMap()

  @Test
  fun `instance ID is the host name and the storage root of podman info`() {
    val launcher = FixtureCliLauncher("info-json")
    val result = operations(launcher).run { runBlocking { instanceId() } }
    assertEquals(listOf("podman", "info", "--format", "json"), launcher.calls.single())
    assertEquals("localhost.localdomain:/var/lib/containers/storage", success(result).value.value)
  }

  @Test
  fun `instance ID of an unknown connection is a missing prerequisite`() {
    val launcher = FixtureCliLauncher("connection-missing-ps")
    val parameters = PodmanConnectionParameters(connection = "no-such-connection").toMap()
    val result = operations(launcher, parameters).run { runBlocking { instanceId() } }
    assertEquals(listOf("podman", "--connection", "no-such-connection", "info", "--format", "json"), launcher.calls.single())
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
  }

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
  fun `discovery finds one candidate for each system connection`() {
    val launcher = FixtureCliLauncher("connection-list")
    val candidates = runBlocking { PodmanEngineProvider(launcher).discover(TestAccessEnvironment) }
    assertEquals(listOf("podman", "system", "connection", "list", "--format", "json"), launcher.calls.single())
    assertEquals(
      listOf("podman-machine-default", "podman-machine-default-root"),
      candidates.map { PodmanConnectionParameters.of(it.parameters).connection },
    )
    assertTrue(candidates.all { it.providerId == PODMAN_PROVIDER_ID && it.accessEnvironment == TestAccessEnvironment })
  }

  @Test
  fun `discovery without system connections finds the native engine`() {
    val launcher = FixtureCliLauncher("ps-all-connection-user")
    val candidate = runBlocking { PodmanEngineProvider(launcher).discover(TestAccessEnvironment) }.single()
    assertEquals(PodmanConnectionParameters(), PodmanConnectionParameters.of(candidate.parameters))
  }

  companion object {
    private const val RUN_USER_ID = "8f78c0619a792325badfac3a268320079d09f5a4da01d4a3644a5f97ce83eb5d"
  }
}
