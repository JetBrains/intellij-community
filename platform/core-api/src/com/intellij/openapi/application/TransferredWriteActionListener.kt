// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import org.jetbrains.annotations.ApiStatus
import java.util.EventListener

/**
 * Listener for write action transfers from a background thread to the EDT.
 *
 * Register this listener with [com.intellij.openapi.application.ex.ApplicationEx.addTransferredWriteActionListener].
 *
 * @param T state captured on the background thread and passed to the EDT
 */
@ApiStatus.Internal
interface TransferredWriteActionListener<T> : EventListener {
  /**
   * Runs on the originating background thread before the write action transfers to the EDT.
   * The background thread still holds the write lock here.
   *
   * @return state to pass to [transferredWriteActionStarted] and [transferredWriteActionFinished]
   */
  fun beforeWriteActionTransferred(): T

  /**
   * Runs on the EDT after write access transfers, before the transferred action runs.
   */
  fun transferredWriteActionStarted(state: T) {}

  /**
   * Runs on the EDT after the transferred action finishes, while the EDT still holds write access.
   */
  fun transferredWriteActionFinished(state: T) {}
}
