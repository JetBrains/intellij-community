// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.util.NlsSafe;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A suite or a test of a Gradle run. Several test events of Gradle can give one node, see {@link BeforeSuiteEventProcessor}.
 */
@ApiStatus.Internal
public final class GradleTestNode {
  private final @Nullable GradleTestNode myParent;
  private final @NotNull @NlsSafe String myName;
  private final @NotNull String myLocationUrl;
  private final boolean myIsSuite;

  // The state of the test event processors.
  boolean wasStarted;
  boolean isInProgress;
  @Nullable TestEventResult lastResult;

  GradleTestNode(@Nullable GradleTestNode parent, @NotNull @NlsSafe String name, @NotNull String locationUrl, boolean isSuite) {
    myParent = parent;
    myName = name;
    myLocationUrl = locationUrl;
    myIsSuite = isSuite;
  }

  /**
   * The suite of the node, or {@code null} at the top level.
   */
  public @Nullable GradleTestNode getParent() {
    return myParent;
  }

  public @NotNull @NlsSafe String getName() {
    return myName;
  }

  /**
   * The location of the node, in the form of {@link com.intellij.execution.testframework.JavaTestLocator}.
   */
  public @NotNull String getLocationUrl() {
    return myLocationUrl;
  }

  public boolean isSuite() {
    return myIsSuite;
  }
}
