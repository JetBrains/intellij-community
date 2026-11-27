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
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collection;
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
@ParameterizedClass(name = "{1}", quoteTextArguments = false)
@MethodSource("data")
public class JUnit4CustomParameterizedIntegrationTest {

  public static final String CLASS_NAME = "a.Test1";
  private static final String METHOD_NAME = "simple";

  public static Collection<Object[]> data() {
    return Arrays.asList(createParams("com.tngtech.junit.dataprovider:junit4-dataprovider:2.6", "dataProvider", "[1: 1]"),
                         createParams("com.carrotsearch.randomizedtesting:randomizedtesting-runner:2.7.8", "randomizedtesting", "[value=1]"),
                         createParams("com.google.testparameterinjector:test-parameter-injector:1.19", "testparameterinjector", "[1]"),
                         createParams("com.google.testparameterinjector:test-parameter-injector:1.19", "testparameterinjectorfield", "[a=1]")
    );
  }

  private static Object[] createParams(final String mavenId, String src, String paramString) {
    return new Object[]{mavenId, src, paramString};
  }

  @Parameter(0)
  public String myMavenId;

  @Parameter(1)
  public String mySrc;

  @Parameter(2)
  public String myParamString;

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/params/") + mySrc)
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("com.google.guava:guava:33.5.0-jre"), getRepoManager());
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor(myMavenId), getRepoManager());
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit:junit:4.12"), getRepoManager());
  }

  @Test
  public void executeOneParameter() throws ExecutionException {
    ProcessOutput processOutput = doStartProcess(myParamString);
    String testOutput = processOutput.out.toString();
    emptyError(processOutput);
    assertTrue(testOutput.contains("Test1"), testOutput);
    assertFalse(testOutput.contains("Test2"), testOutput);
  }

  @Test
  public void executeNoParameters() throws ExecutionException {
    ProcessOutput processOutput = doStartProcess(null);
    String testOutput = processOutput.out.toString();
    emptyError(processOutput);
    assertTrue(testOutput.contains("Test1"), testOutput);
    assertTrue(testOutput.contains("Test2"), testOutput);
  }

  private ProcessOutput doStartProcess(String paramString) throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), CLASS_NAME);
    assertNotNull(psiClass);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, false)[0]);
    JUnitConfiguration configuration = myFixture.createConfiguration(testMethod);
    configuration.setProgramParameters(paramString);
    return doStartTestsProcess(configuration);
  }

  private static void emptyError(ProcessOutput out) {
    List<String> errors = out.err.stream().filter(s -> !s.startsWith("WARNING: ")).toList();
    assertEquals(List.of(), errors);
  }
}
