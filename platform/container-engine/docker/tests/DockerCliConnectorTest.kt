// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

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

/** Runs the Docker connector and the Docker provider on the recorded output of Docker 29. */
class DockerCliConnectorTest : EngineCliContractTest() {
  override val providerId: EngineProviderId = DOCKER_PROVIDER_ID
  override val defaultExecutable: String = "docker"
  override fun connector(launcher: EngineCliLauncher): EngineConnector = DockerCliConnector(launcher)
  override fun provider(launcher: EngineCliLauncher): EngineProvider = DockerEngineProvider(launcher)
  override val image: String = "alpine:latest"
  override val runUserId: String = RUN_USER_ID
  override val exitedId: String = "4ba5ea76b50837184c72bdb434f5531d0b7929e439dec578cb4543bc901d54e8"
  override val emptyListFixture: String = "ps-all-empty"
  override val notRunningListFixture: String = "context-colima-ps"
  override val notRunningInspectFixture: String = "context-colima-container-inspect"
  override val unknownSelectorFixture: String = "context-missing-ps"
  override val unknownSelector: String = "no-such-context"
  override val otherErrorExitCode: Int = 1
  override val fullParameters: Map<String, String> = DockerConnectionParameters(executable = "/opt/docker", context = "colima").toMap()
  override val selectorKey: String = DockerConnectionParameters.CONTEXT_KEY
  override fun parametersRoundTrip(parameters: Map<String, String>): Map<String, String> = DockerConnectionParameters.of(parameters).toMap()

  @Test
  fun `instance ID is the ID of docker info`() {
    val launcher = FixtureCliLauncher("info-json")
    val result = operations(launcher).run { runBlocking { instanceId() } }
    assertEquals(listOf("docker", "info", "--format", "json"), launcher.calls.single())
    assertEquals("5c2ac7c8-88ce-4395-87d4-ebf836bf23dd", success(result).value.value)
  }

  @Test
  fun `instance ID of an engine that does not run is a missing prerequisite`() {
    val launcher = FixtureCliLauncher("context-colima-info")
    val result = operations(launcher, DockerConnectionParameters(context = "colima").toMap()).run { runBlocking { instanceId() } }
    assertEquals(listOf("docker", "--context", "colima", "info", "--format", "json"), launcher.calls.single())
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
  }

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
  fun `discovery finds one candidate for each context`() {
    val launcher = FixtureCliLauncher("context-ls")
    val candidates = runBlocking { DockerEngineProvider(launcher).discover(TestAccessEnvironment) }
    assertEquals(listOf("docker", "context", "ls", "--format", "json"), launcher.calls.single())
    assertEquals(listOf("colima", "default", "desktop-linux", "podman"), candidates.map { DockerConnectionParameters.of(it.parameters).context })
    assertTrue(candidates.all { it.providerId == DOCKER_PROVIDER_ID && it.accessEnvironment == TestAccessEnvironment })
  }

  companion object {
    private const val RUN_USER_ID = "037c6cac2d4b4c2b1730461bbab091f6d1a2788dc2a6417779137cffaa961c0f"
  }
}
