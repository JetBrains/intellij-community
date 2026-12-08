// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.externalSystem.model.task.event.TestFailure;
import com.intellij.openapi.util.NlsSafe;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Hears what happens to the suites and the tests of a Gradle run.
 * <p>
 * The test event processors read the test events of Gradle and call a listener. A suite starts with its first test, and
 * after its parent. So a suite without tests does not start and does not finish.
 */
@ApiStatus.Internal
public interface GradleTestListener {
  /**
   * The suite has a test that starts. A suite that finished can start again, when Gradle runs it in several parts.
   */
  void suiteStarted(@NotNull GradleTestNode suite);

  void testStarted(@NotNull GradleTestNode test);

  /**
   * The test failed.
   *
   * @param failures each failure of the test, and after it each cause of the failure. So a listener does not read
   *                 {@link TestFailure#getCauses()}.
   */
  void testFailed(@NotNull GradleTestNode test, @NotNull List<TestFailure> failures);

  void testIgnored(@NotNull GradleTestNode test);

  /**
   * The test ended. A test that failed, or that Gradle ignored, said so before.
   *
   * @param duration how long the test ran, in milliseconds.
   */
  void testFinished(@NotNull GradleTestNode test, long duration);

  /**
   * A part of the suite ended. A suite can finish more than one time after one start, when Gradle runs it in several parts.
   *
   * @param result   {@link TestEventResult#FAILURE} when this part or a part before it failed.
   * @param duration how long the part ran, in milliseconds.
   */
  void suiteFinished(@NotNull GradleTestNode suite, @NotNull TestEventResult result, long duration);

  /**
   * The node printed the text.
   *
   * @param node {@code null} for the output outside the suites and the tests.
   */
  void testOutput(@Nullable GradleTestNode node, @NotNull @NlsSafe String text, boolean isStdOut);
}
