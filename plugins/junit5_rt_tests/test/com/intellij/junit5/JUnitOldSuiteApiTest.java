// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit5;

import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import jetbrains.buildServer.messages.serviceMessages.BaseTestMessage;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestFinished;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@ParameterizedClass(name = "junit-jupiter-{0}", quoteTextArguments = false)
@MethodSource("data")
public class JUnitOldSuiteApiTest {
  public static Collection<Object[]> data() {
    return Arrays.asList(new Object[]{JUnitRtConstants.JUNIT5_VERSION, JUnitRtConstants.JUNIT5_PLATFORM_VERSION},
                         new Object[]{JUnitRtConstants.JUNIT6_VERSION, JUnitRtConstants.JUNIT6_PLATFORM_VERSION});
  }

  @Parameter(0)
  public String myJupiterVersion;

  @Parameter(1)
  public String myPlatformVersion;

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(_ -> VfsUtilCore.pathToUrl(JUnitTestData.getTestDataPath() + "/integration/oldSuiteApi"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    ModuleRootModificationUtil.updateModel(f.getModule(), model -> model.addContentEntry(f.getTestContentRoot())
      .addSourceFolder(f.getTestContentRoot() + "/test", true));
    final ArtifactRepositoryManager repoManager = getRepoManager();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", myJupiterVersion), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-suite-api", myPlatformVersion),
                 repoManager);
  }

  @Test
  public void runClass() throws Exception {
    ProcessOutput processOutput = doStartTestsProcess(createRunClassConfiguration("org.example.impl.MyTest"));
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);

    List<ServiceMessage> messages = processOutput.messages;

    Map<String, TestStarted> tests = getStartedTests(messages);
    assertEquals(Set.of("java:test://org.example.impl.MyTest/test"),
                 tests.values().stream().map(t -> t.getAttributes().get("locationHint")).collect(Collectors.toSet()));
    assertEquals(Set.of(), getTestIds(messages, TestFailed.class));
    assertEquals(tests.keySet(), getTestIds(messages, TestFinished.class));
  }

  @NotNull
  private RunConfiguration createRunClassConfiguration(final String className) {
    PsiClass aClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass(className, GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    assertInstanceOf(JUnitConfiguration.class, configuration);
    return configuration;
  }


  private static Map<String, TestStarted> getStartedTests(List<ServiceMessage> messages) {
    return messages.stream().filter(TestStarted.class::isInstance).map(TestStarted.class::cast)
      .collect(Collectors.toMap(t -> t.getAttributes().get("id"), t -> t));
  }


  private static <T extends BaseTestMessage> Set<String> getTestIds(List<ServiceMessage> messages, Class<T> clazz) {
    return messages.stream().filter(clazz::isInstance).map(clazz::cast).map(o -> o.getAttributes().get("id")).collect(Collectors.toSet());
  }
}