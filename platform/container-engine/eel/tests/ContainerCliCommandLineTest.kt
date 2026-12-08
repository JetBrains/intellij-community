// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.DockerCliConnector
import com.intellij.platform.containerEngine.docker.DockerConnectionParameters
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.PodmanCliConnector
import com.intellij.platform.containerEngine.podman.PodmanConnectionParameters
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The deployment through the real CLI connectors with a launcher that records each process command line.
 *
 * The deployment runs exactly two processes: `container inspect` with the short ID, and `exec -i` of `/bin/sh` with the full ID.
 * It runs no `system dial-stdio`, no `cp` and no command with a TTY.
 */
class ContainerCliCommandLineTest {
  private val scope = CoroutineScope(Job())

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  private fun deploy(
    providerId: EngineProviderId,
    connector: (RecordingCliLauncher) -> EngineConnector,
    parameters: Map<String, String>,
    inspectOutput: EngineCliOutput,
  ): List<List<String>> = timeoutRunBlocking {
    val launcher = RecordingCliLauncher(inspectOutput)
    val provider = FakeProvider(providerId) { connection ->
      EngineResult.Success(checkNotNull(connector(launcher).operations(connection)))
    }
    val environment = FakeEnvironment(listOf(connection(providerId, parameters)), provider)
    val descriptor = ContainerEelRoots.descriptorOf(providerId, FULL_ID, CONNECTION_KEY)!!
    val machine = ContainerEelMachines(scope, environment, shellOpeningStarter { FakeSession().session }).machine(descriptor)!!
    machine.toEelApi(descriptor)
    launcher.commandLines
  }

  @Test
  fun `Docker with a context`() {
    val commandLines = deploy(DOCKER_PROVIDER_ID, ::DockerCliConnector, DockerConnectionParameters(context = "colima").toMap(), dockerInspect("running"))
    assertEquals(
      listOf(
        listOf("docker", "--context", "colima", "container", "inspect", SHORT_ID),
        listOf("docker", "--context", "colima", "exec", "-i", FULL_ID, "/bin/sh"),
      ),
      commandLines,
    )
  }

  @Test
  fun `Docker without a context and with an executable`() {
    val parameters = DockerConnectionParameters(executable = "/opt/docker/bin/docker").toMap()
    val commandLines = deploy(DOCKER_PROVIDER_ID, ::DockerCliConnector, parameters, dockerInspect("running"))
    assertEquals(
      listOf(
        listOf("/opt/docker/bin/docker", "container", "inspect", SHORT_ID),
        listOf("/opt/docker/bin/docker", "exec", "-i", FULL_ID, "/bin/sh"),
      ),
      commandLines,
    )
  }

  @Test
  fun `Podman with a system connection`() {
    val parameters = PodmanConnectionParameters(connection = "podman-machine-default-root").toMap()
    val commandLines = deploy(PODMAN_PROVIDER_ID, ::PodmanCliConnector, parameters, podmanInspect("running"))
    assertEquals(
      listOf(
        listOf("podman", "--connection", "podman-machine-default-root", "container", "inspect", SHORT_ID),
        listOf("podman", "--connection", "podman-machine-default-root", "exec", "-i", FULL_ID, "/bin/sh"),
      ),
      commandLines,
    )
  }

  @Test
  fun `Podman without a system connection`() {
    val commandLines = deploy(PODMAN_PROVIDER_ID, ::PodmanCliConnector, emptyMap(), podmanInspect("running"))
    assertEquals(
      listOf(
        listOf("podman", "container", "inspect", SHORT_ID),
        listOf("podman", "exec", "-i", FULL_ID, "/bin/sh"),
      ),
      commandLines,
    )
  }

  @Test
  fun `an exited container runs only the inspect process`() {
    val launcher = RecordingCliLauncher(dockerInspect("exited"))
    val error = assertThrows<ContainerEelUnavailableException> {
      timeoutRunBlocking {
        val operations = checkNotNull(DockerCliConnector(launcher).operations(connection(DOCKER_PROVIDER_ID)))
        val environment = FakeEnvironment(listOf(connection(DOCKER_PROVIDER_ID)),
                                          FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
        resolveDeployTarget(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!, environment)
      }
    }
    assertEquals(ContainerEelUnavailableException.Reason.NOT_RUNNING, error.reason)
    assertEquals(listOf(listOf("docker", "container", "inspect", SHORT_ID)), launcher.commandLines)
  }

  @Test
  fun `an ambiguous or unknown short ID gives a missing container`() {
    // The engine prints `[]` and an error for a short ID that no container or more than one container has.
    val output = EngineCliOutput(1, "[]\n".toByteArray(), "Error response from daemon: Multiple IDs found with provided prefix: $SHORT_ID\n")
    val launcher = RecordingCliLauncher(output)
    val error = assertThrows<ContainerEelUnavailableException> {
      timeoutRunBlocking {
        val operations = checkNotNull(DockerCliConnector(launcher).operations(connection(DOCKER_PROVIDER_ID)))
        val environment = FakeEnvironment(listOf(connection(DOCKER_PROVIDER_ID)),
                                          FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
        resolveDeployTarget(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!, environment)
      }
    }
    assertEquals(ContainerEelUnavailableException.Reason.MISSING_CONTAINER, error.reason)
    assertEquals(1, launcher.commandLines.size)
  }

  private fun dockerInspect(status: String): EngineCliOutput = EngineCliOutput(
    exitCode = 0,
    stdout = """[{"Id":"$FULL_ID","Name":"/ijpl-263058-test","State":{"Status":"$status"},"Config":{"Image":"alpine:latest"}}]""".toByteArray(),
    stderr = "",
  )

  private fun podmanInspect(status: String): EngineCliOutput = EngineCliOutput(
    exitCode = 0,
    stdout = """[{"Id":"$FULL_ID","Name":"ijpl-263058-test","State":{"Status":"$status"},"ImageName":"docker.io/library/alpine:latest"}]""".toByteArray(),
    stderr = "",
  )
}
