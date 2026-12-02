// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelUnavailableException
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * The IDE cannot reach a container of a saved engine connection. [failure] tells the user the reason.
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
    /** The saved connections have no connection with the ID of the root path, or the IDE has no saved connections. */
    CONNECTION_NOT_FOUND,

    /** The IDE has no provider for the engine of the connection. */
    PROVIDER_NOT_FOUND,

    /** The connection uses another engine than the root path. */
    PROVIDER_MISMATCH,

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
 * @property details the lines of the program output, for example the last lines of the stderr of the deployment shell.
 * They come from a tool, so a caller that shows them as HTML must escape them.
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
    ContainerEelUnavailableException.Reason.CONNECTION_NOT_FOUND -> ContainerEngineEelBundle.message("container.summary.connection.not.found")
    ContainerEelUnavailableException.Reason.PROVIDER_NOT_FOUND -> ContainerEngineEelBundle.message("container.summary.provider.not.found")
    ContainerEelUnavailableException.Reason.PROVIDER_MISMATCH -> ContainerEngineEelBundle.message("container.summary.provider.mismatch")
    ContainerEelUnavailableException.Reason.UNSUPPORTED -> ContainerEngineEelBundle.message("container.summary.unsupported")
    ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE -> ContainerEngineEelBundle.message("container.summary.missing.prerequisite")
    ContainerEelUnavailableException.Reason.MISSING_CONTAINER -> ContainerEngineEelBundle.message("container.summary.not.found")
    ContainerEelUnavailableException.Reason.NOT_RUNNING -> ContainerEngineEelBundle.message("container.summary.not.running")
    ContainerEelUnavailableException.Reason.FAILURE -> ContainerEngineEelBundle.message("container.summary.engine.failed")
    ContainerEelUnavailableException.Reason.AGENT_EXITED -> ContainerEngineEelBundle.message("container.summary.agent.exited")
  }
