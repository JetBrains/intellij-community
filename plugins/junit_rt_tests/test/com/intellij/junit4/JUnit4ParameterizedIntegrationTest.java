// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnit4ParameterizedIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/parameterized"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit:junit:4.13"), getRepoManager());
  }

  //IDEA-146578
  @Test
  public void testParameterizedPattern() throws ExecutionException {
    JUnitConfiguration configuration = new JUnitConfiguration("pattern", myFixture.getProject());
    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "a.BaseTest");
    assertNotNull(psiClass);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName("simple", false)[0]);
    PsiClass test1 = myFixture.findClass(myFixture.getModule(), "a.Test1");
    PsiClass test2 = myFixture.findClass(myFixture.getModule(), "a.Test2");
    ReadAction.runBlocking(() -> configuration.bePatternConfiguration(Arrays.asList(test1, test2), testMethod));
    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String testOutput = processOutput.out.toString();
    assertEquals(List.of(), processOutput.err);
    assertTrue(testOutput.contains("Test11"), testOutput);
    assertTrue(testOutput.contains("Test12"), testOutput);
    assertTrue(testOutput.contains("Test12"), testOutput);
    assertTrue(testOutput.contains("Test22"), testOutput);
    assertFalse(testOutput.contains("another"), testOutput);
  }

  @Test
  public void testSingleMethod() throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "a.Test3");
    assertNotNull(psiClass);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName("simple", false)[0]);
    JUnitConfiguration configuration = myFixture.createConfiguration(testMethod);

    configuration.setProgramParameters("[0]");
    ProcessOutput processOutput = doStartTestsProcess(configuration);

    String testOutput = processOutput.out.toString();
    assertEquals(List.of(), processOutput.err);
    assertTrue(testOutput.contains("Test3[1]"), testOutput);
  }
}
