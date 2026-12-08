// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.testFramework.EngineCliContractTest
import com.intellij.platform.containerEngine.testFramework.FixtureCliLauncher
import com.intellij.platform.containerEngine.testFramework.TestAccessEnvironment
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Runs the Docker connector and the Docker provider on the recorded output of Docker 29. */
class DockerCliConnectorTest : EngineCliContractTest() {
  override val providerId: EngineProviderId = DOCKER_PROVIDER_ID
  override val defaultExecutable: String = "docker"
  override fun connector(launcher: EngineCliLauncher): EngineConnector = DockerCliConnector(launcher)
  override fun provider(launcher: EngineCliLauncher): EngineProvider = DockerEngineProvider(launcher)
  override val image: String = "alpine:latest"
  override val runUserId: String = RUN_USER_ID
  override val exitedId: String = "4ba5ea76b50837184c72bdb434f5531d0b7929e439dec578cb4543bc901d54e8"
  override val startStopId: String = "b0d9b51252e155e9a04b6f24ec01f16c0a6c30ef2ddbf8dae6fa8f6c4bb71d5b"
  override val emptyListFixture: String = "ps-all-empty"
  override val notRunningListFixture: String = "context-colima-ps"
  override val notRunningInspectFixture: String = "context-colima-container-inspect"
  override val unknownSelectorFixture: String = "context-missing-ps"
  override val unknownSelector: String = "no-such-context"
  override val missingContainerExitCode: Int = 1
  override val otherErrorExitCode: Int = 1
  override val fullParameters: Map<String, String> = DockerConnectionParameters(executable = "/opt/docker", context = "colima").toMap()
  override val selectorKey: String = DockerConnectionParameters.CONTEXT_KEY
  override fun parametersRoundTrip(parameters: Map<String, String>): Map<String, String> = DockerConnectionParameters.of(parameters).toMap()

  @Test
  fun `exec with user, working directory and environment`() {
    val launcher = FixtureCliLauncher()
    val request = ContainerExecRequest(listOf("id"), user = "nobody", workingDirectory = "/tmp", environment = mapOf("A" to "1", "B" to "x y"))
    operations(launcher, DockerConnectionParameters(executable = "/opt/docker", context = "desktop-linux").toMap())
      .run { runBlocking { exec(ContainerRef(DOCKER_PROVIDER_ID, RUN_USER_ID), request) } }
    assertEquals(
      listOf("/opt/docker", "--context", "desktop-linux", "exec", "-i", "-u", "nobody", "-w", "/tmp", "-e", "A=1", "-e", "B=x y", RUN_USER_ID, "id"),
      launcher.calls.single(),
    )
  }

  @Test
  fun `start and stop use the global arguments`() {
    val launcher = FixtureCliLauncher("start-stopped", "stop-running")
    val operations = operations(launcher, DockerConnectionParameters(executable = "/opt/docker", context = "desktop-linux").toMap())
    success(runBlocking { operations.start(ContainerRef(DOCKER_PROVIDER_ID, startStopId)) })
    success(runBlocking { operations.stop(ContainerRef(DOCKER_PROVIDER_ID, startStopId)) })
    assertEquals(
      listOf(
        listOf("/opt/docker", "--context", "desktop-linux", "container", "start", startStopId),
        listOf("/opt/docker", "--context", "desktop-linux", "container", "stop", startStopId),
      ),
      launcher.calls,
    )
  }

  @Test
  fun `discovery finds one candidate for each context`() {
    val launcher = FixtureCliLauncher("context-ls")
    val candidates = success(runBlocking { DockerEngineProvider(launcher).discover(TestAccessEnvironment) }).value
    assertEquals(listOf("docker", "context", "ls", "--format", "json"), launcher.calls.single())
    assertEquals(listOf("colima", "default", "desktop-linux", "podman"), candidates.map { DockerConnectionParameters.of(it.parameters).context })
    assertTrue(candidates.all { it.providerId == DOCKER_PROVIDER_ID && it.accessEnvironment == TestAccessEnvironment })
  }

  @Test
  fun `discovery marks the current context as the default of the tool`() {
    val candidates = success(runBlocking { DockerEngineProvider(FixtureCliLauncher("context-ls")).discover(TestAccessEnvironment) }).value
    assertEquals(listOf("desktop-linux"), candidates.filter { it.isToolDefault }.map { DockerConnectionParameters.of(it.parameters).context })
  }

  @Test
  fun `the tool default is the current context and runs the executable of the parameters`() {
    val launcher = FixtureCliLauncher("context-ls", "context-ls")
    val provider = DockerEngineProvider(launcher)

    val parameters = DockerConnectionParameters(executable = "/opt/docker").toMap()
    val custom = runBlocking { provider.toolDefaultContext(TestAccessEnvironment, parameters) }
    val default = runBlocking { provider.toolDefaultContext(TestAccessEnvironment, emptyMap()) }

    assertEquals("desktop-linux", success(custom).value)
    assertEquals("desktop-linux", success(default).value)
    assertEquals(
      listOf(listOf("/opt/docker", "context", "ls", "--format", "json"), listOf("docker", "context", "ls", "--format", "json")),
      launcher.calls,
    )
  }

  @Test
  fun `the tool default without a current context is a missing prerequisite`() {
    val output = EngineCliOutput(0, """{"Name":"colima"}""".encodeToByteArray(), "")
    val launcher = FixtureCliLauncher().apply { runResult = EngineResult.Success(output) }

    val result = runBlocking { DockerEngineProvider(launcher).toolDefaultContext(TestAccessEnvironment, emptyMap()) }

    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
    assertEquals("The tool docker did not report its default context.", missing.reason)
    assertFalse(missing.isExecutableAbsent)
  }

  @Test
  fun `the display name of a context is the name of its candidate`() {
    val provider = DockerEngineProvider(FixtureCliLauncher("context-ls"))
    val candidate = success(runBlocking { provider.discover(TestAccessEnvironment) }).value.first { it.isToolDefault }
    assertEquals(candidate.name, provider.displayNameOfContext("desktop-linux"))
    assertEquals(provider.displayName, provider.displayNameOfContext(null))
  }

  @Test
  fun `a context without the current field is not the default of the tool`() {
    val output = EngineCliOutput(0, """{"Name":"colima"}""".encodeToByteArray(), "")
    assertEquals(listOf(DockerContext("colima")), success(DockerCli.parseContexts(output)).value)
  }

  @Test
  fun `discovery of a CLI without contexts is an empty success`() {
    val candidates = success(runBlocking { DockerEngineProvider(FixtureCliLauncher("ps-all-empty")).discover(TestAccessEnvironment) }).value
    assertEquals(emptyList<Any>(), candidates)
  }

  companion object {
    private const val RUN_USER_ID = "037c6cac2d4b4c2b1730461bbab091f6d1a2788dc2a6417779137cffaa961c0f"
  }
}
