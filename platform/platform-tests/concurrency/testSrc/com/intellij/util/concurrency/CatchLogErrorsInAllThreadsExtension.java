// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.concurrency;

import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.TestLoggerFactory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Fails the test with the first error that a thread logs with a throwable during the test.
 * The check covers all threads, also the threads of an executor that catches the error.
 * Each logged error also gets all the actions of {@link LoggedErrorProcessor.Action}.
 * The extension starts the check before the {@code @BeforeEach} methods and ends it after the {@code @AfterEach} methods.
 */
final class CatchLogErrorsInAllThreadsExtension implements BeforeEachCallback, AfterEachCallback {
  static {
    Logger.setFactory(TestLoggerFactory.class);
  }

  private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(CatchLogErrorsInAllThreadsExtension.class);

  private record State(@NotNull AtomicReference<Throwable> loggedError, @NotNull AccessToken token) {
  }

  @Override
  public void beforeEach(@NotNull ExtensionContext context) {
    AtomicReference<Throwable> loggedError = new AtomicReference<>();
    AccessToken token = LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
      @Override
      public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message, String @NotNull [] details, @Nullable Throwable t) {
        if (t != null) {
          loggedError.compareAndSet(null, t);
        }
        return EnumSet.allOf(Action.class);
      }
    });
    context.getStore(NAMESPACE).put(State.class, new State(loggedError, token));
  }

  @Override
  public void afterEach(@NotNull ExtensionContext context) {
    State state = context.getStore(NAMESPACE).remove(State.class, State.class);
    if (state == null) {
      return;
    }
    try {
      Throwable e = state.loggedError().getAndSet(null);
      if (e != null) {
        throw new AssertionError(e);
      }
    }
    finally {
      state.token().finish();
    }
  }
}
