// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * The suites and the tests of one Gradle run. The test event processors build the tree from the test events of Gradle,
 * and tell each change of it to the listener.
 */
@ApiStatus.Internal
public final class GradleTestTree {
  private final @NotNull Project myProject;
  private final @NotNull BooleanSupplier myShowInternalTestNodes;
  private final @NotNull GradleTestListener myListener;

  // The node of each Gradle test event id. Several ids can share one node.
  private final @NotNull Map<String, GradleTestNode> myNodes = new HashMap<>();

  /**
   * @param showInternalTestNodes whether the tree keeps the nodes of the Gradle test executors and one node per repeated suite.
   */
  public GradleTestTree(@NotNull Project project, @NotNull BooleanSupplier showInternalTestNodes, @NotNull GradleTestListener listener) {
    myProject = project;
    myShowInternalTestNodes = showInternalTestNodes;
    myListener = listener;
  }

  @NotNull Project getProject() {
    return myProject;
  }

  boolean isShowInternalTestNodes() {
    return myShowInternalTestNodes.getAsBoolean();
  }

  @NotNull GradleTestListener getListener() {
    return myListener;
  }

  /**
   * The node of {@code id}, or {@code null} for the top level and for an id without a node.
   */
  @Nullable GradleTestNode findNode(@Nullable String id) {
    return myNodes.get(id);
  }

  void registerNode(@NotNull String id, @NotNull GradleTestNode node) {
    myNodes.put(id, node);
  }
}
