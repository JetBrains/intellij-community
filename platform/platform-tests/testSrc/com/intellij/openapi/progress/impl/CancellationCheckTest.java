// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.progress.impl;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.util.Clock;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class CancellationCheckTest {

  private final ProgressIndicator myProgressIndicator = new ProgressIndicatorBase();

  @AfterEach
  public void reset() {
    Clock.reset();
  }

  @Test
  public void testNormal() {
    EdtTestUtil.runInEdtAndWait(() -> {
      int period = 10;
      int times = 10;
      CancellationCheck cancellation = new CancellationCheck(times * period);

      runWithCheckCancellation(cancellation, period, times, 1);
    });
  }

  @Test
  public void testReentrant() {
    EdtTestUtil.runInEdtAndWait(() -> {
      int period = 10;
      int times = 5;
      CancellationCheck cancellation = new CancellationCheck(times * period);

      runWithCheckCancellation(cancellation, period, times, 3);
    });
  }

  @Test
  public void testExceededThreshold(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        CancellationCheck cancellation = new CancellationCheck(1);

        assertThrowsWithMessage(Throwable.class,
                                "AWT-EventQueue-0 last checkCanceled was ",
                                () -> {
                                  runWithCheckCancellation(cancellation, 10, 1, 1);
                                });
      });
    });
  }


  @Test
  public void testTraceLastCheck(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        CancellationCheck cancellation = new CancellationCheck(1000);

        try {
          cancellation.withCancellationCheck(() -> {
            Clock.setTime(1L);
            myProgressIndicator.checkCanceled();
            Clock.setTime(10L);
            myProgressIndicator.checkCanceled();
            Clock.setTime(1000L);
            myProgressIndicator.checkCanceled();
            Clock.setTime(10000L);
            myProgressIndicator.checkCanceled();
            return null;
          });
          fail("This code should not be executed");
        }
        catch (AssertionError e) {
          Throwable cancellationFailure = e.getCause();
          if (cancellationFailure == null) throw e;
          assertTrue(cancellationFailure.getMessage().startsWith("AWT-EventQueue-0 last checkCanceled was 9000 ms ago"));
          Throwable lastRecordedCheck = cancellationFailure.getCause();
          assertEquals("previous check cancellation call", lastRecordedCheck.getMessage());
        }
      });
    });
  }

  private void runWithCheckCancellation(CancellationCheck cancellation, int period, int times, int depth) {
    Clock.setTime(1L);
    cancellation.withCancellationCheck(() -> {
      for (int attempt = 0; attempt < times * 2; attempt++) {
        myProgressIndicator.checkCanceled();
        Clock.setTime(Clock.getTime() + period);
        if (depth - 1 > 0) {
          runWithCheckCancellation(cancellation, period, times, depth - 1);
        }
      }
      return null;
    });
  }

  /**
   * Checks that the code throws the exception with the message part. A logged error that wraps the exception counts too.
   */
  private static void assertThrowsWithMessage(@NotNull Class<? extends Throwable> exceptionClass,
                                              @NotNull String expectedErrorMsgPart,
                                              @NotNull ThrowableRunnable<?> runnable) {
    Throwable cause = null;
    try {
      runnable.run();
    }
    catch (Throwable e) {
      cause = e;
      while (cause instanceof TestLoggerFactory.TestLoggerAssertionError && cause.getCause() != null) {
        cause = cause.getCause();
      }
    }
    if (cause == null) {
      fail("'" + exceptionClass.getName() + "' must have been thrown, but the computation completed successfully instead");
    }
    if (!exceptionClass.isInstance(cause)) {
      throw new AssertionError("Expected instance of: " + exceptionClass + " actual: " + cause.getClass(), cause);
    }
    String message = cause.getMessage() == null ? "" : cause.getMessage();
    assertTrue(message.contains(expectedErrorMsgPart),
               cause.getClass() + " message was expected to contain '" + expectedErrorMsgPart + "', but got: '" + message + "'");
  }
}
