// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineCliCall
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DockerCli
import com.intellij.platform.containerEngine.podman.PodmanCli
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * The [ContainerFailure] of each cause of a failed engine CLI: the summary, the headline and the detail lines.
 * The outputs are the recorded outputs of the fixtures `url-down-ps` of Podman and `context-missing-ps` of Docker.
 */
class ContainerEngineFailureTest {
  private val podmanList = "podman ps -a --no-trunc --format json"
  private val dockerList = "docker ps -a --no-trunc --format json"

  private fun output(exitCode: Int, stdout: String, stderr: String, commandLine: String) =
    EngineCliOutput(exitCode, stdout.encodeToByteArray(), stderr, commandLine)

  private fun missing(result: EngineResult<*>) = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)

  private fun failure(result: EngineResult<*>) = assertInstanceOf(EngineResult.Failure::class.java, result)

  @Test
  fun `the engine does not run`() {
    val stderr = """
      Cannot connect to Podman. Please verify your connection to the Linux system using `podman system connection list`
      Error: unable to connect to Podman socket: dial unix /tmp/no-such.sock: connect: no such file or directory
    """.trimIndent()

    val failure = missing(PodmanCli.parseList(output(125, "", stderr, podmanList))).toContainerFailure()

    assertEquals("Engine not running", failure.summary)
    assertEquals("The Podman engine does not run or does not answer.", failure.headline)
    assertEquals(listOf("Command: $podmanList", "Exit code: 125") + stderr.lines(), failure.details)
  }

  @Test
  fun `an unknown context and an unknown system connection have their own short cause`() {
    val docker = missing(DockerCli.parseList(output(1, "", """context "no-such-context": context not found""", dockerList)))
    val podman = missing(PodmanCli.parseList(output(125, "", """connection "no-such" not found""", podmanList)))

    assertEquals("Context not found", docker.toContainerFailure().summary)
    assertEquals("The Docker context 'no-such-context' does not exist.", docker.toContainerFailure().headline)
    assertEquals("System connection not found", podman.toContainerFailure().summary)
    assertEquals("The Podman system connection 'no-such' does not exist.", podman.toContainerFailure().headline)
  }

  @Test
  fun `a process that did not start`() {
    val message = "CreateProcess error=5, Access is denied"
    val noExitCode = EngineCliCall.NoExitCode.NOT_STARTED
    val call = EngineCliCall("podman ps", exitCode = null, output = message, noExitCode = noExitCode)
    val result = EngineResult.Failure(null, message, call)

    val failure = result.toContainerFailure("Podman")

    assertEquals("Cannot start the CLI", failure.summary)
    assertEquals("The IDE cannot start the Podman CLI.", failure.headline)
    assertEquals(listOf("Command: podman ps", "The process did not start.", message), failure.details)
  }

  @Test
  fun `a tool that did not answer in time`() {
    val result = EngineResult.MissingPrerequisite(
      "docker in Local machine did not answer in 20 seconds.",
      summary = "Engine did not answer",
      call = EngineCliCall(dockerList, exitCode = null, output = "", noExitCode = EngineCliCall.NoExitCode.TIMED_OUT),
    )

    val failure = result.toContainerFailure()

    assertEquals("Engine did not answer", failure.summary)
    assertEquals("docker in Local machine did not answer in 20 seconds.", failure.headline)
    assertEquals(listOf("Command: $dockerList", "The process did not end in time."), failure.details)
  }

  @Test
  fun `a process that ended and gave no exit code`() {
    val call = EngineCliCall("docker ps", exitCode = null, output = "", noExitCode = EngineCliCall.NoExitCode.UNKNOWN)
    val result = EngineResult.Failure(null, "", call, EngineResult.Failure.Kind.LOST)

    val failure = result.toContainerFailure("Docker")

    assertEquals("CLI gave no exit code", failure.summary)
    assertEquals("The Docker CLI ended and gave no exit code.", failure.headline)
    assertEquals(listOf("Command: docker ps", "The process gave no exit code."), failure.details)
  }

  @Test
  fun `an exit code that no rule knows`() {
    val failure = failure(DockerCli.parseList(output(2, "", "boom\n", dockerList))).toContainerFailure("Docker")

    assertEquals("CLI failed", failure.summary)
    assertEquals("The Docker CLI failed with the exit code 2.", failure.headline)
    assertEquals(listOf("Command: $dockerList", "Exit code: 2", "boom"), failure.details)
  }

  @Test
  fun `an answer that the IDE cannot read has the parser message and the start of the output`() {
    val failure = failure(DockerCli.parseList(output(0, "29.9.2\n", "", dockerList))).toContainerFailure("Docker")

    assertEquals("Cannot read the answer", failure.summary)
    assertEquals("The IDE cannot read the answer of the Docker CLI.", failure.headline)
    assertEquals(listOf("Command: $dockerList", "Exit code: 0"), failure.details.take(2))
    assertEquals("29.9.2", failure.details.last())
    assertEquals(true, failure.details.size >= 4, failure.details.toString())
  }

  @Test
  fun `a failure without a call has the end of its stderr, and a missing prerequisite without a summary has the generic one`() {
    val failure = EngineResult.Failure(3, "first\nsecond\n").toContainerFailure("Docker")
    assertEquals(listOf("first", "second"), failure.details)

    val generic = EngineResult.MissingPrerequisite("No connector.").toContainerFailure()
    assertEquals(ContainerFailure("Engine not available", "No connector."), generic)
  }
}
