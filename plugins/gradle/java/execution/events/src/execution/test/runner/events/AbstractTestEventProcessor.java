// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.execution.testframework.JavaTestLocator;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * @author Vladislav.Soroka
 */
public abstract class AbstractTestEventProcessor implements TestEventProcessor {

  private final GradleTestTree myTestTree;

  public AbstractTestEventProcessor(GradleTestTree testTree) {
    this.myTestTree = testTree;
  }

  public GradleTestTree getTestTree() {
    return myTestTree;
  }

  protected @NotNull GradleTestListener getListener() {
    return getTestTree().getListener();
  }

  protected Project getProject() {
    return getTestTree().getProject();
  }

  protected boolean isSuite() {
    return false;
  }

  /**
   * The node of {@code testId}, or {@code null} for the top level and for an id without a node.
   */
  protected @Nullable GradleTestNode findNode(@Nullable String testId) {
    return getTestTree().findNode(testId);
  }

  protected void registerNode(@NotNull String testId, @NotNull GradleTestNode node) {
    getTestTree().registerNode(testId, node);
  }

  protected boolean showInternalTestNodes() {
    return getTestTree().isShowInternalTestNodes();
  }

  protected @NotNull GradleTestNode createNode(
    @Nullable String parentTestId,
    @NotNull String suiteName,
    @NotNull String className,
    @Nullable String methodName,
    @NotNull String displayName
  ) {
    var project = getProject();
    var isSuite = isSuite();
    var parent = findNode(parentTestId);
    var eventConverter = new GradleTestEventConverter(project, parent, isSuite, suiteName, className, methodName, displayName);
    var aClassName = eventConverter.getConvertedClassName();
    var aMethodName = eventConverter.getConvertedMethodName();
    var aParamName = eventConverter.getConvertedParameterName();
    var aDisplayName = eventConverter.getConvertedDisplayName();
    var locationProtocol = isSuite ? JavaTestLocator.SUITE_PROTOCOL : JavaTestLocator.TEST_PROTOCOL;
    var locationUrl = JavaTestLocator.createLocationUrl(locationProtocol, aClassName, aMethodName, aParamName);
    return new GradleTestNode(parent, aDisplayName, locationUrl, isSuite);
  }
}
