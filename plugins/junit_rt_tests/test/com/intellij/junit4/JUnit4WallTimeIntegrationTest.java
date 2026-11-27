// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiClass;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestSuiteFinished;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnit4WallTimeIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/wallTime"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit", "junit", "4.13.2"), getRepoManager());
  }

  @AfterEach
  void tearDown() {
    Registry.get("test.use.suite.duration").resetToDefault();
  }

  @Test
  public void testWallTimeEnabled() throws ExecutionException {
    Registry.get("test.use.suite.duration").setValue(true);

    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "org.example.WallTimeSuiteTest");
    assertNotNull(psiClass);
    ProcessOutput processOutput = doStartTestsProcess(myFixture.createConfiguration(psiClass));

    ServiceMessage suite = ContainerUtil.find(processOutput.messages, TestSuiteFinished.class::isInstance);
    long duration = Long.parseLong(suite.getAttributes().get("duration"));
    // @AfterClass (200ms) + @Test (100ms) = >= 300ms
    assertTrue(duration >= 300, "Suite duration should be >= 300ms (@Test 100ms + @AfterClass 200ms) but was " + duration);
  }

  @Test
  public void testEnclosedSuiteIncludesBeforeClassInWallTime() throws ExecutionException {
    Registry.get("test.use.suite.duration").setValue(true);

    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "org.example.WallTimeEnclosedSuiteTest");
    assertNotNull(psiClass);
    ProcessOutput processOutput = doStartTestsProcess(myFixture.createConfiguration(psiClass));

    ServiceMessage suite = ContainerUtil.find(processOutput.messages, m -> m instanceof TestSuiteFinished && "InnerTest".equals(m.getAttributes().get("name")));
    assertNotNull(suite);
    long duration = Long.parseLong(suite.getAttributes().get("duration"));
    // @BeforeClass (250ms) + two @Test methods (150ms each) = >= 550ms
    assertTrue(duration >= 550, "InnerTest suite duration should be >= 550ms (@BeforeClass 250ms + tests 300ms) but was " + duration);
  }

  @Test
  public void testWallTimeDisabled() throws ExecutionException {
    Registry.get("test.use.suite.duration").setValue(false);

    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "org.example.WallTimeSuiteTest");
    assertNotNull(psiClass);
    ProcessOutput processOutput = doStartTestsProcess(myFixture.createConfiguration(psiClass));

    ServiceMessage enteredMatrix = ContainerUtil.find(processOutput.messages, m -> "enteredTheMatrix".equals(m.getMessageName()));
    assertNull(enteredMatrix.getAttributes().get("durationStrategy"));

    ServiceMessage suite = ContainerUtil.find(processOutput.messages, TestSuiteFinished.class::isInstance);
    assertNull(suite.getAttributes().get("duration"));
  }
}