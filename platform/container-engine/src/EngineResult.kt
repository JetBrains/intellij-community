// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.util.NlsSafe
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls

/**
 * One call of an engine CLI, as the user sees it in the details of a failure. The text comes from the tool, so it is not localized.
 *
 * @property commandLine the executable with its arguments as one display string.
 * @property exitCode the exit code of the process, or null when no process ended with an exit code.
 * For example, the process did not start, did not end in time, or wrote too much output. [noExitCode] tells which.
 * @property noExitCode the reason for a null [exitCode]. It has no meaning when the call has an exit code.
 * @property output the end of the error output of the process. The size has a limit.
 * For an unreadable answer, it is the parser message and the start of the output.
 * For a process that did not start, it is the message of the launcher.
 */
@ApiStatus.Internal
class EngineCliCall(
  val commandLine: @NlsSafe String,
  val exitCode: Int?,
  val output: @NlsSafe String,
  val noExitCode: NoExitCode = NoExitCode.UNKNOWN,
) {
  /** Why a call has no exit code. */
  enum class NoExitCode {
    /** The OS or the launcher did not start the process. */
    NOT_STARTED,

    /** The process did not end in the time limit, and the launcher killed it. */
    TIMED_OUT,

    /** The process started and gave no exit code, for example because it wrote too much output or the environment lost it. */
    UNKNOWN,
  }
}

/**
 * The result of an engine operation.
 *
 * A [Success] with an empty list means that the engine answered and has no rows. Each other case is a distinct failure.
 */
@ApiStatus.Internal
sealed interface EngineResult<out T> {
  class Success<T>(val value: T) : EngineResult<T>

  /** The provider or the chosen connector has no such operation. */
  data object Unsupported : EngineResult<Nothing>

  /**
   * Something that the connection needs is absent: an executable, a connector, a running engine, or an answer of the tool in time.
   *
   * @property reason the sentence that tells the cause. It is the title of the failed engine in the UI.
   * @property isExecutableAbsent true when the access environment has no such executable. It is false for each other reason.
   * @property summary a short cause without a final period, for example "Engine not running". The file chooser shows it as a comment.
   * It is null when the producer has no more exact text than the generic one.
   * @property call the call of the CLI that gave this result, or null when no CLI call gave it.
   */
  class MissingPrerequisite(
    val reason: @Nls String,
    val isExecutableAbsent: Boolean = false,
    val summary: @Nls String? = null,
    val call: EngineCliCall? = null,
  ) : EngineResult<Nothing> {
    /** Returns the same result with [call]. */
    fun withCall(call: EngineCliCall): MissingPrerequisite = MissingPrerequisite(reason, isExecutableAbsent, summary, call)
  }

  /** The engine answered, and it has no container for the given reference. */
  data object MissingContainer : EngineResult<Nothing>

  /**
   * The engine or its tool failed.
   *
   * @property exitCode the exit code of the tool, or null when no tool process ended.
   * @property stderr the end of the error output of the tool. The launcher limits its size.
   * @property call the call of the CLI that failed, or null when no CLI call gave this result.
   * @property kind the cause of the failure, see [Kind].
   */
  class Failure(
    val exitCode: Int?,
    val stderr: @NonNls String,
    val call: EngineCliCall? = null,
    val kind: Kind = if (exitCode == null) Kind.NOT_STARTED else Kind.EXIT_CODE,
  ) : EngineResult<Nothing> {
    init {
      require(kind != Kind.EXIT_CODE || exitCode != null) { "A failure of the kind EXIT_CODE needs an exit code" }
    }

    enum class Kind {
      /** The launcher could not start the process, for example because the OS refused to start the file. */
      NOT_STARTED,

      /** The process started, and the launcher lost it before it gave an exit code. */
      LOST,

      /** The process ended with a non-zero exit code that no rule knows. */
      EXIT_CODE,

      /** The process wrote an answer that the IDE cannot read: the parser failed, or the output is over the limit. */
      UNREADABLE_OUTPUT,
    }

    /** Returns the same result with [call]. */
    fun withCall(call: EngineCliCall): Failure = Failure(exitCode, stderr, call, kind)
  }
}

/** Returns a [EngineResult.Success] with the value that [transform] gives. Each other result stays the same. */
@ApiStatus.Internal
inline fun <T, R> EngineResult<T>.mapSuccess(transform: (T) -> R): EngineResult<R> =
  when (this) {
    is EngineResult.Success -> EngineResult.Success(transform(value))
    is EngineResult.Unsupported -> this
    is EngineResult.MissingPrerequisite -> this
    is EngineResult.MissingContainer -> this
    is EngineResult.Failure -> this
  }
