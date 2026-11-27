// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build.output

import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Accepts the build process output text chunk by chunk.
 */
@Internal
interface BuildOutputTextDispatcher {

  /**
   * Passes a chunk of the build process output.
   * Suspends while the consumers of the output are behind.
   *
   * Note: Thread unsafe, must not be called concurrently.
   */
  suspend fun notifyTextAvailable(text: BuildOutputText)

  /**
   * Passes the buffered output and suspends until it is processed.
   *
   * All the [notifyTextAvailable] calls must complete before the call of this function.
   */
  suspend fun close()
}
