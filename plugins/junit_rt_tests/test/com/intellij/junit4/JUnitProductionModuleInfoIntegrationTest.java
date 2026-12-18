// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClass;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestFinished;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.junit4.JUnitRtTestData.getTestDataUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Runs the tests of a module that has a {@code module-info.java} only in the production sources.
 * The descriptor does not export the package of the tests.
 * It requires JUnit only in the tests whose name ends with {@code RequiresJUnit}.
 * It uses a service of the JDK only in the tests whose name ends with {@code UsesJdkService}.
 * The IDE downloads the JUnit engine in the tests whose name ends with {@code WithoutEngine}.
 * The class path has a JUnit module without a module that it requires in the tests whose name ends with {@code WithoutRequiredModule}.
 */
@TestApplication
public class JUnitProductionModuleInfoIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        name -> getTestDataUrl(name.endsWith("RequiresJUnit") ? "productionModuleInfoRequiresJUnit" :
                               name.endsWith("UsesJdkService") ? "productionModuleInfoUsesJdkService" : "productionModuleInfo"))
      .withTestProjectJdk(() -> JavaSdk.getInstance().createJdk("TEST_JDK", IdeaTestUtil.requireRealJdkHome(), false))
      .withLanguageLevel(LanguageLevel.JDK_17)
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    String contentRoot = f.getTestContentRoot();
    ModuleRootModificationUtil.updateModel(f.getModule(), model -> {
      ContentEntry contentEntry = model.addContentEntry(contentRoot);
      contentEntry.addSourceFolder(contentRoot + "/src", false);
      contentEntry.addSourceFolder(contentRoot + "/test", true);
    });
    String testName = f.getTestName(false);
    String junitVersion = testName.endsWith("JUnit6") ? "6.0.0" : "5.13.0";
    List<String> artifacts = testName.endsWith("WithoutEngine") ? List.of("junit-jupiter-api", "junit-jupiter-params")
                                                                : List.of("junit-jupiter");
    for (String artifact : artifacts) {
      addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", artifact, junitVersion));
    }
    if (testName.endsWith("WithoutRequiredModule")) {
      addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-testkit", "1.13.0",
                                                                          true, List.of("org.assertj:assertj-core")));
    }
  }

  @Test
  public void testClassInPackageThatModuleDoesNotExport() throws ExecutionException {
    doTest("app.internal.GreeterTest", 1);
  }

  @Test
  public void testParameterizedTest() throws ExecutionException {
    doTest("app.internal.GreeterParamTest", 2);
  }

  @Test
  public void testParameterizedTestOnJUnit6() throws ExecutionException {
    doTest("app.internal.GreeterParamTest", 2);
  }

  @Test
  public void testParameterizedTestWithoutEngine() throws ExecutionException {
    doTest("app.internal.GreeterParamTest", 2);
  }

  @Test
  public void testModuleThatRequiresJUnit() throws ExecutionException {
    doTest("app.internal.GreeterTest", 3);
  }

  @Test
  public void testModuleThatUsesJdkService() throws ExecutionException {
    doTest("app.internal.GreeterTest", 1);
  }

  @Test
  public void testJUnitModuleWithoutRequiredModule() throws ExecutionException {
    doTest("app.internal.GreeterTest", 1);
  }

  private void doTest(String qualifiedName, int testCount) throws ExecutionException {
    PsiClass aClass = myFixture.findClass(myFixture.getModule(), qualifiedName);
    assertNotNull(aClass);
    RunConfiguration runConfiguration = myFixture.createConfiguration(aClass);
    JUnitConfiguration configuration = assertInstanceOf(JUnitConfiguration.class, runConfiguration);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertEquals(List.of(), processOutput.err);
    assertEquals(List.of(), ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
    assertEquals(testCount, ContainerUtil.count(processOutput.messages, TestFinished.class::isInstance),
                 "output: " + processOutput.out + "\n messages: " + processOutput.messages);
  }
}
