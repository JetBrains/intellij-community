// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.JavaTestUtil;
import com.intellij.execution.actions.CreateAction;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ExecutionDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ApplicationContextConfigurationTest {
  private static final String PACKAGE_NAME = "apackage";
  private static final String SHORT_CLASS_NAME = "SampleClass";
  private static final String CLASS_NAME = PACKAGE_NAME + "." + SHORT_CLASS_NAME;

  private final TestFixture<ConfigurationTestFixture> fixture =
    configurationTestFixture(ConfigurationTestFixture.Options.configuration().withTestDataPath(JavaTestUtil.getJavaTestDataPath()));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    myFixture.addModule("commonConfiguration");
  }

  @Test
  public void testApplication() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiMethod psiMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName("main", false)[0]);
    ApplicationConfiguration configuration = myFixture.createConfiguration(psiMethod);
    assertEquals(CLASS_NAME, configuration.getMainClassName());
    assertEquals(configuration.suggestedName(), configuration.getName());
    assertEquals(SHORT_CLASS_NAME, configuration.getName());
  }

  @Test
  public void testApplicationFromConsoleContext() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiMethod psiMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName("main", false)[0]);
    ApplicationConfiguration configuration = myFixture.createConfiguration(psiMethod);
    RunnerAndConfigurationSettingsImpl settings =
      new RunnerAndConfigurationSettingsImpl(RunManagerImpl.getInstanceImpl(myFixture.getProject()), configuration);
    ExecutionEnvironment e = ExecutionEnvironmentBuilder.createOrNull(DefaultRunExecutor.getRunExecutorInstance(), settings).build();
    MapDataContext dataContext = new MapDataContext();
    dataContext.put(ExecutionDataKeys.EXECUTION_ENVIRONMENT, e);
    AnActionEvent event = TestActionEvent.createTestEvent(dataContext);
    new CreateAction().update(event);
    assertTrue(event.getPresentation().isEnabledAndVisible());
  }
}
