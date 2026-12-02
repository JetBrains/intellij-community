// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.eel.EelUnavailableException
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * The IDE cannot reach a container of a saved engine connection. The message tells the user the reason.
 *
 * It is a [EelUnavailableException.Conclusive] error: the reason is known, and a new attempt after a fix can succeed.
 */
@ApiStatus.Internal
class ContainerEelUnavailableException(
  val reason: Reason,
  message: @Nls String,
  cause: Throwable?,
) : EelUnavailableException.Conclusive(message, cause) {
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

  override fun copyForCaller(): EelUnavailableException = ContainerEelUnavailableException(reason, message, this)
}
