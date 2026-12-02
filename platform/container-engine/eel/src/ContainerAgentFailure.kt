// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.diagnostic.ExceptionWithAttachments
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.ijent.IjentProcessExited
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.util.Collections
import java.util.IdentityHashMap

/** The maximum number of stderr lines in the message of [agentExitMessage]. */
internal const val AGENT_STDERR_TAIL_LINES: Int = 10

/** The maximum length of one stderr line in the message of [agentExitMessage], without the ellipsis. */
private const val AGENT_STDERR_LINE_MAX_LENGTH = 300

/** The name of the attachment of [IjentProcessExited] with the stderr of the process. */
private const val STDERR_ATTACHMENT = "stderr"

/** The exit code in the message of [IjentProcessExited]. The exception has no property for it. */
private val EXIT_CODE_REGEX = Regex("""\bthe code (-?\d+)\b""")

/** The known causes of a failed start of the remote agent in a container. */
internal enum class AgentExitCause {
  /** A tool of the deployment shell cannot write, because the file system of the container is read-only. */
  READ_ONLY_FILE_SYSTEM,

  /** The engine cannot start `/bin/sh` in the container. */
  NO_SHELL,

  UNKNOWN,
}

/**
 * Translates a failed deployment of [target] into an error that the user can act on.
 *
 * The function looks for [IjentProcessExited] in the causes and the suppressed errors of [error].
 * It reads the stderr of the deployment shell from its attachment, see [agentExitMessage].
 * The result keeps [error] as the cause, so the log keeps the stack and the label of the session.
 *
 * @return null when [error] has no [IjentProcessExited], or when it already is a [ContainerEelUnavailableException].
 */
internal fun agentExitFailureOrNull(error: EelUnavailableException, target: ContainerDeployTarget): ContainerEelUnavailableException? {
  if (error is ContainerEelUnavailableException) return null
  val exits = relatedErrors(error).filterIsInstance<IjentProcessExited>()
  // A copy of the exception for a caller has no attachments. Its cause is the original exception with the stderr.
  val exit = exits.firstOrNull { stderrOf(it) != null } ?: exits.firstOrNull() ?: return null
  val exitCode = EXIT_CODE_REGEX.find(exit.message)?.groupValues?.get(1)?.toIntOrNull()
  val stderr = stderrOf(exit).orEmpty()
  return ContainerEelUnavailableException(
    ContainerEelUnavailableException.Reason.AGENT_EXITED,
    agentExitMessage(target.name, exitCode, stderr),
    error,
  )
}

/**
 * Returns the message of a failed start of the remote agent in the container [containerName].
 *
 * The first line tells the cause, see [agentExitCause]. It makes sense alone, because the row of a root shows only it.
 * The next lines are the last [AGENT_STDERR_TAIL_LINES] lines of [stderr] that are not blank, without the leading and trailing spaces.
 *
 * @param exitCode the exit code of the process, or null when it is not known.
 */
internal fun agentExitMessage(containerName: @NlsSafe String, exitCode: Int?, stderr: @NlsSafe String): @Nls String {
  val headline = when (agentExitCause(stderr)) {
    AgentExitCause.READ_ONLY_FILE_SYSTEM -> ContainerEngineEelBundle.message("container.agent.read.only.file.system")
    AgentExitCause.NO_SHELL -> ContainerEngineEelBundle.message("container.agent.no.shell")
    AgentExitCause.UNKNOWN -> when (exitCode) {
      null -> ContainerEngineEelBundle.message("container.agent.exited.no.exit.code", containerName)
      else -> ContainerEngineEelBundle.message("container.agent.exited", containerName, exitCode.toString())
    }
  }
  val tail = stderrTail(stderr)
  return if (tail.isEmpty()) headline else headline + "\n" + tail.joinToString("\n")
}

/**
 * Returns the known cause in the [stderr] of a failed deployment.
 *
 * - [AgentExitCause.READ_ONLY_FILE_SYSTEM]: a line has the text of the error `EROFS`, "Read-only file system".
 * - [AgentExitCause.NO_SHELL]: a line names a quoted `/bin/sh` and says that it is not found.
 *   Docker writes `exec: "/bin/sh": stat /bin/sh: no such file or directory`, and Podman quotes the path with backticks.
 *   A shell writes `/bin/sh: 1: mktemp: not found` without the quotes, so a missing tool is not a missing shell.
 */
internal fun agentExitCause(stderr: String): AgentExitCause {
  val lines = stderr.lineSequence().map { it.lowercase() }.toList()
  return when {
    lines.any { "read-only file system" in it } -> AgentExitCause.READ_ONLY_FILE_SYSTEM
    lines.any { line -> QUOTED_SHELL_PATHS.any { it in line } && ("not found" in line || "no such file or directory" in line) } ->
      AgentExitCause.NO_SHELL
    else -> AgentExitCause.UNKNOWN
  }
}

@NonNls
private val QUOTED_SHELL_PATHS = listOf("\"/bin/sh\"", "`/bin/sh`", "'/bin/sh'")

private fun stderrTail(stderr: String): List<@NlsSafe String> =
  stderr.lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .toList()
    .takeLast(AGENT_STDERR_TAIL_LINES)
    .map { if (it.length <= AGENT_STDERR_LINE_MAX_LENGTH) it else it.take(AGENT_STDERR_LINE_MAX_LENGTH) + "…" }

private fun stderrOf(error: ExceptionWithAttachments): String? =
  error.attachments.firstOrNull { it.path == STDERR_ATTACHMENT }?.displayText

/** Returns [error], its causes and its suppressed errors, each error once. */
private fun relatedErrors(error: Throwable): List<Throwable> {
  val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
  val queue = ArrayDeque(listOf(error))
  while (queue.isNotEmpty()) {
    val next = queue.removeFirst()
    if (!visited.add(next)) continue
    next.cause?.let(queue::addLast)
    next.suppressed.forEach(queue::addLast)
  }
  return visited.toList()
}
