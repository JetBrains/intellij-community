// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls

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
   * @property isExecutableAbsent true when the access environment has no such executable. It is false for each other reason.
   */
  class MissingPrerequisite(val reason: @Nls String, val isExecutableAbsent: Boolean = false) : EngineResult<Nothing>

  /** The engine answered, and it has no container for the given reference. */
  data object MissingContainer : EngineResult<Nothing>

  /**
   * The engine or its tool failed.
   *
   * @property exitCode the exit code of the tool, or null when no tool process ended.
   * @property stderr the end of the error output of the tool. The launcher limits its size.
   */
  class Failure(val exitCode: Int?, val stderr: @NonNls String) : EngineResult<Nothing>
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
