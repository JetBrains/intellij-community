// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the tests of the pull up twins. A test of {@link #KNOWN_GAPS} must fail with the failure of its gap, so it fails once the gap is
 * gone. A twin with a test in {@link #KNOWN_GAPS} registers this extension with {@code @ExtendWith}.
 */
final class PullUpKnownGapsExtension implements InvocationInterceptor {
  /**
   * @param reason  what ModPlan does not do yet, and where it is done
   * @param failure the start of the message of the failure that the tests of the gap give
   * @param tests   the names of the tests as {@code Class.testName}
   */
  private record KnownGap(@NotNull String reason, @NotNull String failure, @NotNull List<String> tests) {
  }

  private static final List<KnownGap> KNOWN_GAPS = List.of(
    new KnownGap("D3: a match that needs a change of the return type of a method with overriders is not offered. The legacy step " +
                 "changes the signature with ChangeSignatureProcessor, which cannot run in an edit, and it changes the overriders too.",
                 "/ReplaceDuplicatesChangingReturnTypeWithOverrider_after.java",
                 List.of("PullUpOnModPlanTest.testReplaceDuplicatesChangingReturnTypeWithOverrider")),
    new KnownGap("D3: the overrider is a class beside the source class, so it overrides the method only after the move. The match is not " +
                 "offered, because the legacy step would change the return type of that overrider too.",
                 "/ReplaceDuplicatesChangingReturnTypeWithNeighbourOverrider_after.java",
                 List.of("PullUpOnModPlanTest.testReplaceDuplicatesChangingReturnTypeWithNeighbourOverrider")));

  @Override
  public void interceptTestMethod(@NotNull Invocation<Void> invocation,
                                  @NotNull ReflectiveInvocationContext<Method> invocationContext,
                                  @NotNull ExtensionContext extensionContext) throws Throwable {
    String testName = extensionContext.getRequiredTestClass().getSimpleName() + "." + extensionContext.getRequiredTestMethod().getName();
    KnownGap gap = ContainerUtil.find(KNOWN_GAPS, candidate -> candidate.tests().contains(testName));
    if (gap == null) {
      invocation.proceed();
      return;
    }
    Throwable failure = null;
    try {
      invocation.proceed();
    }
    catch (Throwable e) {
      failure = e;
    }
    assertNotNull(failure, "The known gap is gone: remove " + testName + " from KNOWN_GAPS. The gap was: " + gap.reason());
    String message = String.valueOf(failure.getMessage());
    assertTrue(message.startsWith(gap.failure()), message);
  }
}
