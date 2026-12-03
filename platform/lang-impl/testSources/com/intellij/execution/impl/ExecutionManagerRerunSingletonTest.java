// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.execution.impl;

import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManagerConfig;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.idea.IJIgnore;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ExecutionManagerRerunSingletonTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private boolean myRestartRequiresConfirmation;

  @BeforeEach
  public void setUp() {
    RunManagerConfig config = RunManagerImpl.getInstanceImpl(projectFixture.get()).getConfig();
    myRestartRequiresConfirmation = config.isRestartRequiresConfirmation();
    config.setRestartRequiresConfirmation(false);
  }

  @AfterEach
  public void tearDown() {
    ExecutionTestUtil.terminateAllRunningDescriptors(ExecutionManager.getInstance(projectFixture.get()));
    RunManagerConfig config = RunManagerImpl.getInstanceImpl(projectFixture.get()).getConfig();
    config.setRestartRequiresConfirmation(myRestartRequiresConfirmation);
  }

  @IJIgnore(issue = "IDEA-354952")
  @Test
  public void testRerunSingleton() {
    EdtTestUtil.runInEdtAndWait(() -> doTestRerunSingleton(projectFixture.get()));
  }

  private static void doTestRerunSingleton(@NotNull Project project) {
    ExecutionManagerImpl executionManager = ExecutionManagerImpl.getInstance(project);

    FakeRunConfiguration rc = new FakeRunConfiguration(project, true);
    RunnerAndConfigurationSettingsImpl settings = new RunnerAndConfigurationSettingsImpl(
      RunManagerImpl.getInstanceImpl(project), rc, false
    );

    ExecutionEnvironment env1 = createEnv(project, settings);
    executionManager.restartRunProfile(env1);
    UIUtil.dispatchAllInvocationEvents();
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    ProcessHandler processHandler1 = getProcessHandler(executionManager);

    ExecutionEnvironment env2 = createEnv(project, settings);
    executionManager.restartRunProfile(env2);
    // Dispatching all events at this point will run into an endless cycle, because
    // runContentDescriptors of the same type are asked to terminate and then are awaited for termination:
    // com.intellij.execution.impl.ExecutionManagerImpl.awaitTermination
    //
    // However, the created processHandler is not willing to terminate on the first request (surviveSoftKill=true).
    // It will be terminated on the second request: executionManager.restartRunProfile(env3)

    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    ProcessHandler processHandler2 = getProcessHandler(executionManager);
    assertSame(processHandler1, processHandler2);
    assertTrue(processHandler1.isProcessTerminating());

    ExecutionEnvironment env3 = createEnv(project, settings);
    executionManager.restartRunProfile(env3);
    UIUtil.dispatchAllInvocationEvents();

    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    FakeProcessHandler processHandler3 = getProcessHandler(executionManager);
    assertNotSame(processHandler1, processHandler3);

    assertTrue(!processHandler3.isProcessTerminating() && !processHandler3.isProcessTerminated());
    processHandler3.killProcess();
  }

  @NotNull
  private static FakeProcessHandler getProcessHandler(@NotNull ExecutionManagerImpl executionManager) {
    RunContentDescriptor descriptor = ExecutionTestUtil.getSingleRunContentDescriptor(executionManager);
    ProcessHandler processHandler = descriptor.getProcessHandler();
    assertNotNull(processHandler);
    return (FakeProcessHandler)processHandler;
  }

  @NotNull
  private static ExecutionEnvironment createEnv(@NotNull Project project, @NotNull RunnerAndConfigurationSettings settings) {
    return new ExecutionEnvironmentBuilder(project, DefaultRunExecutor.getRunExecutorInstance())
      .runnerAndSettings(FakeProgramRunner.INSTANCE, settings)
      .build();
  }
}
