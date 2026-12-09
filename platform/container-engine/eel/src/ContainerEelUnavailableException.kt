// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.EngineCliCall
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.headline
import com.intellij.platform.containerEngine.summary
import com.intellij.platform.eel.EelUnavailableException
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * The IDE cannot reach a container of an engine. [failure] tells the user the reason.
 * The message of the exception is the [ContainerFailure.text] of [failure].
 *
 * It is a [EelUnavailableException.Conclusive] error: the reason is known, and a new attempt after a fix can succeed.
 */
@ApiStatus.Internal
class ContainerEelUnavailableException(
  val reason: Reason,
  val failure: ContainerFailure,
  cause: Throwable?,
) : EelUnavailableException.Conclusive(failure.text, cause) {
  /** Creates an exception whose failure has only the headline [message] and the summary of [reason]. */
  constructor(reason: Reason, message: @Nls String, cause: Throwable?) : this(reason, ContainerFailure(summaryOf(reason), message), cause)

  enum class Reason {
    /** The key of the root path has the form of an earlier version of the IDE. No connection can match it. */
    OUTDATED_PATH,

    /** The IDE has no connection for the key of the root path. */
    CONNECTION_NOT_FOUND,

    /** The IDE has no provider for the engine of the connection. */
    PROVIDER_NOT_FOUND,

    /** [com.intellij.platform.containerEngine.EngineResult.Unsupported]. */
    UNSUPPORTED,

    /** [com.intellij.platform.containerEngine.EngineResult.MissingPrerequisite]. */
    MISSING_PREREQUISITE,

    /**
     * [com.intellij.platform.containerEngine.EngineResult.MissingContainer], or an inspected container with another ID.
     * The engine also gives it for a short ID that more than one container has.
     */
    MISSING_CONTAINER,

    /** The container exists and does not run. */
    NOT_RUNNING,

    /** [com.intellij.platform.containerEngine.EngineResult.Failure]. */
    FAILURE,

    /** The deployment shell or the remote agent exited before the session started, see [agentExitFailureOrNull]. */
    AGENT_EXITED,
  }

  override fun copyForCaller(): EelUnavailableException = ContainerEelUnavailableException(reason, failure, this)
}

/**
 * The reason of a failed connection to a container, in three forms for the user.
 *
 * @property summary a short cause without a final period, for example "Read-only file system".
 * The file chooser shows it as the comment of a root.
 * @property headline the sentences that tell the cause. They do not name the engine connection.
 * @property details the lines about the program that failed, for example the command line, the exit code and the last lines
 * of the stderr of an engine CLI or of the deployment shell. They come from a tool, so a caller that shows them as HTML must escape them.
 */
@ApiStatus.Internal
data class ContainerFailure(
  val summary: @Nls String,
  val headline: @Nls String,
  val details: List<@NlsSafe String> = emptyList(),
) {
  /** The [headline] and the [details], one per line. */
  val text: @Nls String
    get() = if (details.isEmpty()) headline else (listOf(headline) + details).joinToString("\n")
}

/** Returns the [ContainerFailure.summary] of a failure with [reason]. A failed start of the remote agent has a more exact summary. */
internal fun summaryOf(reason: ContainerEelUnavailableException.Reason): @Nls String =
  when (reason) {
    ContainerEelUnavailableException.Reason.OUTDATED_PATH -> ContainerEngineEelBundle.message("container.summary.outdated.path")
    ContainerEelUnavailableException.Reason.CONNECTION_NOT_FOUND -> ContainerEngineEelBundle.message("container.summary.connection.not.found")
    ContainerEelUnavailableException.Reason.PROVIDER_NOT_FOUND -> ContainerEngineEelBundle.message("container.summary.provider.not.found")
    ContainerEelUnavailableException.Reason.UNSUPPORTED -> ContainerEngineEelBundle.message("container.summary.unsupported")
    ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE -> ContainerEngineEelBundle.message("container.summary.engine.unavailable")
    ContainerEelUnavailableException.Reason.MISSING_CONTAINER -> ContainerEngineEelBundle.message("container.summary.not.found")
    ContainerEelUnavailableException.Reason.NOT_RUNNING -> ContainerEngineEelBundle.message("container.summary.not.running")
    ContainerEelUnavailableException.Reason.FAILURE -> ContainerEngineEelBundle.message("container.summary.engine.failed")
    ContainerEelUnavailableException.Reason.AGENT_EXITED -> ContainerEngineEelBundle.message("container.summary.agent.exited")
  }

/**
 * Returns the failure of this result. The headline is [EngineResult.MissingPrerequisite.reason], the title sentence of the engine.
 * The summary is the short cause of the result, or the generic summary of [Reason.MISSING_PREREQUISITE] when the result has none.
 * The details come from the [EngineResult.MissingPrerequisite.call], see [callDetails].
 *
 * Each place that turns a result of an engine CLI into a [ContainerFailure] calls this function or the one for [EngineResult.Failure].
 */
internal fun EngineResult.MissingPrerequisite.toContainerFailure(): ContainerFailure =
  ContainerFailure(
    summary ?: summaryOf(ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE),
    reason,
    call?.let { callDetails(it) }.orEmpty(),
  )

/**
 * Returns the failure of this result of the CLI of the engine [engineName], for example `Docker`.
 * The summary and the headline tell the cause, see [EngineResult.Failure.summary] and [EngineResult.Failure.headline].
 * The details come from the [EngineResult.Failure.call], see [callDetails]. A failure without a call has the end of its stderr.
 * For an unreadable answer, the details start with the parser message, so [callDetails] keeps the first lines.
 */
internal fun EngineResult.Failure.toContainerFailure(engineName: String): ContainerFailure =
  ContainerFailure(
    summary(),
    headline(engineName),
    call?.let { callDetails(it, fromStart = kind == EngineResult.Failure.Kind.UNREADABLE_OUTPUT) } ?: outputTail(stderr),
  )

/**
 * Returns the detail lines of [call]: the command line, the exit code or the statement that the process has none,
 * and then the lines of the output. The output has at most [OUTPUT_TAIL_LINES] lines, from its end or, with [fromStart], from its start.
 * The labels come from the bundle. The values come from the tool, so the lines are not localized.
 */
internal fun callDetails(call: EngineCliCall, fromStart: Boolean = false): List<@NlsSafe String> = buildList {
  if (call.commandLine.isNotBlank()) add(ContainerEngineEelBundle.message("container.call.command", call.commandLine))
  val exitCode = call.exitCode
  add(
    if (exitCode == null) noExitCodeText(call.noExitCode)
    else ContainerEngineEelBundle.message("container.call.exit.code", exitCode.toString())
  )
  addAll(if (fromStart) outputHead(call.output) else outputTail(call.output))
}

private fun noExitCodeText(reason: EngineCliCall.NoExitCode): @Nls String =
  when (reason) {
    EngineCliCall.NoExitCode.NOT_STARTED -> ContainerEngineEelBundle.message("container.call.not.started")
    EngineCliCall.NoExitCode.TIMED_OUT -> ContainerEngineEelBundle.message("container.call.timed.out")
    EngineCliCall.NoExitCode.UNKNOWN -> ContainerEngineEelBundle.message("container.call.no.exit.code")
  }
