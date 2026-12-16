// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.EventListener;

/**
 * Listener for Write-Intent Read Action life cycle.
 */
public interface WriteIntentReadActionListener extends EventListener {
  /**
   * Is called before the {@code action} is started, when the write-intent read lock is not acquired yet.
   */
  default void beforeWriteIntentReadActionStart(@NotNull Class<?> action) {
  }

  /**
   * Is called before the {@code action} is started, when the write-intent read lock is acquired.
   */
  default void writeIntentReadActionStarted(@NotNull Class<?> action) {
  }

  /**
   * Is called after the {@code action} executed, while the write-intent read lock is still acquired.
   */
  default void writeIntentReadActionFinished(@NotNull Class<?> action) {
  }

  /**
   * Is called after {@code action} is finished and the write-intent read lock is released.
   */
  default void afterWriteIntentReadActionFinished(@NotNull Class<?> action) {
  }


  /**
   * Is called before the current thread shares its write-intent read lock with other computations.
   * The current thread still holds the lock exclusively at this point.
   * Each call has a matching call of {@link #beforeWriteLockParallelizationEnds}.
   */
  @ApiStatus.Internal
  default void beforeWriteIntentLockParallelizationStarts() {
  }

  /**
   * Is called before the current thread takes its write-intent read lock back from the other computations.
   * The other computations do not use the lock anymore at this point, and the current thread can run a write action here.
   * A write action that waits for that lock is already visible to {@link ThreadingSupport#isWriteActionPending()}.
   *
   * @param isWriteActionPending whether a write action waits for the lock that the current thread takes back
   */
  @ApiStatus.Internal
  default void beforeWriteLockParallelizationEnds(boolean isWriteActionPending) {
  }
}
