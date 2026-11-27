// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.execution.RunManager;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.util.JavaImplicitClassUtil;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ApplicationConfigurationImplicitClassTest {
  @Language("JAVA") private static final String APPLICATION_CODE =
      """
      public static void main(String[] args) {
      }
      """;
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(ConfigurationTestFixture.Options.configuration());
  private ConfigurationTestFixture myFixture;
  private TestSources mySource;

  @Test
  public void testImplicitApplication() {
    String implicitClassName = "Test1";
    PsiFile file = mySource.createFile(implicitClassName + ".java", APPLICATION_CODE + System.lineSeparator());
    PsiImplicitClass psiImplicitClass = ReadAction.computeBlocking(() -> JavaImplicitClassUtil.getImplicitClassFor(file));
    ApplicationConfiguration configuration = createConfiguration(psiImplicitClass);
    assertNotNull(configuration);
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationException e) {
      fail("Unexpected ConfigurationException: " + e);
    }
    assertEquals(implicitClassName, configuration.getMainClassName());
    assertEquals(implicitClassName, configuration.getRunClass());
    assertTrue(configuration.isImplicitClassConfiguration());
  }

  private void initModule() {
    mySource.initModule();
    mySource.copyJdkFrom(myFixture.getModule());
  }

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    mySource = new TestSources(myFixture.getProject(), myFixture.getTempDir());
    initModule();
  }

  @AfterEach
  void tearDown() {
    mySource.tearDown();
    mySource = null;
  }

  private <T extends RunConfiguration> T createConfiguration(@NotNull PsiElement psiClass) {
    T configuration = myFixture.createConfiguration(psiClass, new MapDataContext());
    RunManagerImpl manager = (RunManagerImpl)RunManager.getInstance(myFixture.getProject());
    manager.setTemporaryConfiguration(new RunnerAndConfigurationSettingsImpl(manager, configuration, false));
    return configuration;
  }
}
