// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.diagnostic.Attachment
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.ijent.IjentProcessExited
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The translation of a failed start of the remote agent into a message for the user.
 *
 * The Docker texts come from a real container. `alpine:latest` with `--read-only` gave the BusyBox read-only text.
 * A `docker exec` of an absent executable gave the no-shell text with the exit code 127.
 * The coreutils read-only text comes from the IDE log of a compose project. The Podman text follows the format of `crun`.
 */
class ContainerAgentFailureTest {
  private val label = "Container docker:$SHORT_ID@${CONNECTION_KEY.value}"

  private val readOnlyBusybox = "mktemp: : Read-only file system"
  private val readOnlyCoreutils = "mktemp: failed to create directory via template '/tmp/tmp.XXXXXXXXXX': Read-only file system"
  private val noShellDocker =
    "OCI runtime exec failed: exec failed: unable to start container process: exec: \"/bin/sh\": stat /bin/sh: no such file or directory"
  private val noShellPodman =
    "Error: crun: executable file `/bin/sh` not found: No such file or directory: OCI runtime attempted to invoke a command that was not found"

  private val readOnlyHeadline: String = ContainerEngineEelBundle.message("container.agent.read.only.file.system")
  private val noShellHeadline: String = ContainerEngineEelBundle.message("container.agent.no.shell")

  @Test
  fun `the details have no line of the tool search of the deployment shell`() {
    val stderr = listOf(
      "whoami is /usr/bin/whoami",
      "mv is a tracked alias for /usr/bin/mv",
      "sha256sum is /usr/bin/sha256sum",
      "shasum: not found",
      "ls is /usr/bin/ls",
      readOnlyCoreutils,
    ).joinToString("\n")

    assertEquals(listOf(readOnlyCoreutils), agentExitFailure("web", 1, stderr).details)
  }

  @Test
  fun `an error of the shell about an absent tool stays in the details`() {
    val stderr = "mkdir is /usr/bin/mkdir\n/bin/sh: 1: mktemp: not found\nsh: mktemp: not found"

    assertEquals(listOf("/bin/sh: 1: mktemp: not found", "sh: mktemp: not found"), agentExitFailure("web", 127, stderr).details)
  }

  @Test
  fun `a read-only file system gives its own summary, headline and the stderr`() {
    for (stderr in listOf(readOnlyBusybox, readOnlyCoreutils)) {
      assertEquals(AgentExitCause.READ_ONLY_FILE_SYSTEM, agentExitCause(stderr))
      assertEquals(ContainerFailure("Read-only file system", readOnlyHeadline, listOf(stderr)), agentExitFailure("web", 1, "$stderr\n"))
    }
    assertEquals("The container has a read-only file system. The remote agent needs a writable temporary directory.", readOnlyHeadline)
  }

  @Test
  fun `an engine that cannot start the shell gives the no-shell summary and headline`() {
    for (stderr in listOf(noShellDocker, noShellPodman)) {
      assertEquals(AgentExitCause.NO_SHELL, agentExitCause(stderr), stderr)
      assertEquals(ContainerFailure("No /bin/sh", noShellHeadline, listOf(stderr)), agentExitFailure("web", 127, stderr))
    }
    assertEquals("The container has no /bin/sh. The IDE needs /bin/sh to start its remote agent.", noShellHeadline)
  }

  @Test
  fun `a missing tool in the shell is not a missing shell`() {
    assertEquals(AgentExitCause.UNKNOWN, agentExitCause("/bin/sh: 1: mktemp: not found"))
    assertEquals(AgentExitCause.UNKNOWN, agentExitCause("/bin/sh: exec: line 3: /tmp/tmp.abc/ijent: not found"))
  }

  @Test
  fun `an unknown stderr gives the generic headline with the name, the exit code and the last lines`() {
    val lines = (1..15).map { "line $it" }
    val stderr = lines.joinToString("\n", postfix = "\n") { "  $it  \n  " }

    val failure = agentExitFailure("compose-web-1", 2, stderr)

    val expectedHeadline: String = ContainerEngineEelBundle.message("container.agent.exited", "compose-web-1", "2")
    assertEquals("The remote agent did not start in the container compose-web-1. Exit code: 2.", expectedHeadline)
    assertEquals("Remote agent did not start", failure.summary)
    assertEquals(expectedHeadline, failure.headline)
    assertEquals(lines.takeLast(OUTPUT_TAIL_LINES), failure.details)
    assertEquals(listOf(expectedHeadline) + lines.takeLast(OUTPUT_TAIL_LINES), failure.text.lines())
  }

  @Test
  fun `an empty stderr gives only the headline`() {
    assertEquals(ContainerEngineEelBundle.message("container.agent.exited", "web", "1"), agentExitFailure("web", 1, "").text)
    assertEquals(ContainerEngineEelBundle.message("container.agent.exited", "web", "1"), agentExitFailure("web", 1, " \n\n ").text)
    assertEquals(emptyList<String>(), agentExitFailure("web", 1, " \n\n ").details)
    assertEquals("The remote agent did not start in the container web.", agentExitFailure("web", null, "").text)
  }

  @Test
  fun `a long stderr line is cut`() {
    val line = agentExitFailure("web", 1, "x".repeat(1000)).details.single()
    assertTrue(line.length < 400, line)
    assertTrue(line.endsWith("…"), line)
  }

  @Test
  fun `each summary is short and no failure names the connection`() {
    val failures = listOf(
      agentExitFailure(SHORT_ID, 1, readOnlyCoreutils),
      agentExitFailure(SHORT_ID, 127, noShellDocker),
      agentExitFailure(SHORT_ID, 1, "Something else"),
      agentExitFailure(SHORT_ID, null, ""),
    )
    for (failure in failures) {
      assertTrue(failure.summary.length <= 30, failure.summary)
      assertFalse(failure.summary.endsWith("."), failure.summary)
      assertFalse(failure.text.contains(CONNECTION_KEY.value), failure.text)
    }
  }

  @Test
  fun `each reason has a short summary`() {
    for (reason in Reason.entries) {
      val summary = summaryOf(reason)
      assertTrue(summary.isNotBlank() && summary.length <= 30, "$reason: $summary")
      assertFalse(summary.endsWith("."), summary)
      assertEquals(summary, ContainerEelUnavailableException(reason, "A headline.", null).failure.summary)
    }
  }

  @Test
  fun `a copy for the caller keeps the failure`() {
    val failure = agentExitFailure("web", 1, readOnlyCoreutils)
    val original = ContainerEelUnavailableException(Reason.AGENT_EXITED, failure, null)

    val copy = original.copyForCaller() as ContainerEelUnavailableException

    assertEquals(failure, copy.failure)
    assertEquals(failure.text, copy.message)
  }

  @Test
  fun `the translation reads the stderr attachment through a copy for the caller`() {
    val original = IjentProcessExited("The process $label suddenly exited with the code 1", null, Attachment("stderr", "$readOnlyCoreutils\n"))
    val copy = original.copyForCaller()
    val target = target()

    val failure = agentExitFailureOrNull(copy, target)!!

    assertEquals(Reason.AGENT_EXITED, failure.reason)
    assertEquals("Read-only file system", failure.failure.summary)
    assertEquals("$readOnlyHeadline\n$readOnlyCoreutils", failure.message)
    assertSame(copy, failure.cause)
    assertFalse(failure.message.contains(CONNECTION_KEY.value), failure.message)
  }

  @Test
  fun `the translation reads the exit code and finds a suppressed exit`() {
    val exit = IjentProcessExited("The process $label suddenly exited with the code 42", null, Attachment("stderr", "boom"))
    val error = EelUnavailableException.CommunicationFailure("Deployment shell command failed", null).apply { addSuppressed(exit) }

    val failure = agentExitFailureOrNull(error, target())!!

    assertEquals(ContainerEngineEelBundle.message("container.agent.exited", "web", "42") + "\nboom", failure.message)
  }

  @Test
  fun `the translation keeps other errors`() {
    val own = ContainerEelUnavailableException(Reason.NOT_RUNNING, "The container does not run.", null)
    assertNull(agentExitFailureOrNull(own, target()))
    assertNull(agentExitFailureOrNull(EelUnavailableException.CommunicationFailure("A lost connection", null), target()))
  }

  private fun target(): ContainerDeployTarget =
    ContainerDeployTarget(
      ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!,
      connection(DOCKER_PROVIDER_ID),
      RecordingOperations(EngineResult.MissingContainer),
      ContainerRef(DOCKER_PROVIDER_ID, FULL_ID),
      "web",
      "Docker",
    )
}
