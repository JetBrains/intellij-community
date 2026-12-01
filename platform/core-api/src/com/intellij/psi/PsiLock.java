// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi;

import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.ui.EDT;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/// The PSI lock of a file. Acquire it with [#lock()] and release it with the token that [#lock()] returns.
///
/// This lock has a special usage pattern: it is acquired on EDT (any call to [com.intellij.psi.impl.source.PsiFileImpl#loadTreeElement()]),
/// or it can be acquired under background write action (during document commit in [com.intellij.psi.impl.DiffLog#doActualPsiChange(PsiFile)])
/// and then it can run a transferred write action (to fire [PsiTreeChangeListener])
/// This pattern leads to a deadlock: transferred write action cannot be executed in the middle of AWT event.
/// To resolve this deadlock, we dispatch important events.
public final class PsiLock {
  private static final long EDT_WAIT_SLICE_MILLIS = 1;

  private static volatile @Nullable Runnable ourUrgentEventsDispatcher;

  private final ReentrantLock myLock = new ReentrantLock();
  private final AccessToken myUnlockToken = AccessToken.create(myLock::unlock);

  /// Sets the `dispatcher` that the EDT runs while it waits for a PSI lock.
  @ApiStatus.Internal
  public static void setUrgentEventsDispatcher(@Nullable Runnable dispatcher) {
    ourUrgentEventsDispatcher = dispatcher;
  }

  @ApiStatus.Internal
  @TestOnly
  public static @Nullable Runnable getUrgentEventsDispatcher() {
    return ourUrgentEventsDispatcher;
  }

  /// Acquires this lock for the current thread and returns a token.
  @ApiStatus.Internal
  public @NotNull AccessToken lock() {
    if (myLock.tryLock()) {
      return myUnlockToken;
    }
    Runnable dispatcher = ourUrgentEventsDispatcher;
    if (dispatcher == null || !EDT.isCurrentThreadEdt()) {
      myLock.lock();
      return myUnlockToken;
    }
    lockOnEdt(dispatcher);
    return myUnlockToken;
  }

  @RequiresEdt(generateAssertion = false)
  private void lockOnEdt(@NotNull Runnable dispatcher) {
    boolean interrupted = false;
    try {
      while (true) {
        dispatcher.run();
        try {
          if (myLock.tryLock(EDT_WAIT_SLICE_MILLIS, TimeUnit.MILLISECONDS)) {
            return;
          }
        }
        catch (InterruptedException e) {
          interrupted = true;
        }
      }
    }
    finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @ApiStatus.Internal
  @TestOnly
  public @NotNull ReentrantLock getLockForTests() {
    if (!ApplicationManager.getApplication().isUnitTestMode()) {
      throw new IllegalStateException("This function is allowed only in unit tests");
    }
    return myLock;
  }
}
