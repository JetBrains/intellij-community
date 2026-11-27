// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit5;

import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.rt.junit.JUnitStarter;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestFinished;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Collection;
import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnitVersionSwitchingIntegrationTest {

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(_ -> VfsUtilCore.pathToUrl(JUnitTestData.getTestDataPath() + "/integration/versionSwitching"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    ModuleRootModificationUtil.updateModel(f.getModule(), model -> model.addContentEntry(f.getTestContentRoot())
      .addSourceFolder(f.getTestContentRoot() + "/test", true));
    ArtifactRepositoryManager repoManager = getRepoManager();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit", "junit", "3.8.2", false, List.of()), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.13.0", false, List.of()),
                 repoManager);
  }

  @Test
  public void testFallbackToJUnit3WhenJUnit4NotOnClasspath() throws Exception {
    GlobalSearchScope moduleScope = GlobalSearchScope.moduleWithLibrariesScope(myFixture.getModule());

    assertNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("org.junit.Test", moduleScope)), "org.junit.Test must not be on the classpath to trigger JUNIT4→JUNIT3 fallback");

    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("org.example.SimpleJUnit3Test",
                                                                        GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "SimpleJUnit3Test not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    ProcessOutput output = doStartTestsProcess(configuration,
                                               params -> replaceJUnitVersion(params, JUnitStarter.JUNIT4_PARAMETER));
    assertEquals(List.of(), output.err);

    assertTrue(output.sys.toString().contains("-junit4"));
    assertTrue(ContainerUtil.exists(output.out, s -> s.contains("junit4.classes.present=false")));

    List<ServiceMessage> messages = output.messages;
    assertEquals(2, messages.stream().filter(TestFinished.class::isInstance).count());
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count());
  }

  @Test
  public void testJUnit5PlatformMissingShowsError() throws Exception {
    GlobalSearchScope moduleScope = GlobalSearchScope.moduleWithLibrariesScope(myFixture.getModule());

    assertNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("org.junit.platform.engine.TestEngine", moduleScope)), "TestEngine must not be on the classpath to trigger JUnit Platform missing error");

    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject())
      .findClass("org.example.SimpleJUnit5Test", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "SimpleJUnit5Test not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    ProcessOutput output = doStartTestsProcess(configuration,
                                               params -> replaceJUnitVersion(params, JUnitStarter.JUNIT5_PARAMETER));

    assertTrue(output.sys.toString().contains("-junit5"));
    assertTrue(ContainerUtil.exists(output.err, s -> s.contains("JUnit Platform is not available")), "stderr must contain the 'JUnit Platform is not available' error message");
    assertTrue(output.messages.isEmpty(), "No test messages should be emitted when JUnit Platform is missing");
  }

  @Test
  public void testJUnit6FallsBackToJUnit5WhenJUnit6NotAvailable() throws Exception {
    addMavenLibs(myFixture.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.13.0"), getRepoManager());

    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject())
      .findClass("org.example.SimpleJUnit5Test", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "SimpleJUnit5Test not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    ProcessOutput output = doStartTestsProcess(configuration,
                                               params -> replaceJUnitVersion(params, JUnitStarter.JUNIT6_PARAMETER));

    assertTrue(ContainerUtil.exists(output.err, s -> s.contains("JUnit 6 cannot be used with the current test runtime classpath. Falling back to JUnit 5.")), "stderr must contain the 'JUnit 6 cannot be used with the current test runtime classpath. Falling back to JUnit 5.' error message");

    assertTrue(output.sys.toString().contains("-junit6"));
    assertTrue(ContainerUtil.exists(output.out, s -> s.contains("junit6.classes.present=false")), "Test output must report that JUnit6 classes are absent (junit6.classes.present=false)");

    List<ServiceMessage> messages = output.messages;
    assertEquals(1, messages.stream().filter(TestFinished.class::isInstance).count(), "Test should finish under JUNIT5 fallback runner");
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count(), "Test should not fail");
  }

  @Test
  public void testJUnit6CheckFallsBackToJUnit5WhenJUnit5HasPriority() throws Exception {
    ArtifactRepositoryManager repoManager = getRepoManager();
    addMavenLibs(myFixture.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.13.0", false, List.of()),
                 repoManager);
    addMavenLibs(myFixture.getModule(),
                 new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-launcher", "1.13.0", false, List.of()),
                 repoManager);
    addMavenLibs(myFixture.getModule(),
                 new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-engine", "1.13.0", false, List.of()),
                 repoManager);
    addMavenLibs(myFixture.getModule(),
                 new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-commons", "1.13.0", false, List.of()),
                 repoManager);

    addMavenLibs(myFixture.getModule(),
                 new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-engine", "6.0.0", false, List.of()),
                 repoManager);

    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());

    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject())
      .findClass("org.example.SimpleJUnit5Test", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "SimpleJUnit5Test not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    ProcessOutput output = doStartTestsProcess(configuration, params -> replaceJUnitVersion(params, JUnitStarter.JUNIT6_PARAMETER));

    assertTrue(ContainerUtil.exists(output.err, s -> s.contains("JUnit 6 cannot be used with the current test runtime classpath. Falling back to JUnit 5.")), "stderr must contain the 'JUnit 6 cannot be used with the current test runtime classpath. Falling back to JUnit 5.' error message");

    assertTrue(output.sys.toString().contains("-junit6"));
    assertTrue(ContainerUtil.exists(output.out, s -> s.contains("junit6.classes.present=false")), "Test output must report that JUnit6 classes are absent (junit6.classes.present=false)");

    List<ServiceMessage> messages = output.messages;
    assertEquals(1, messages.stream().filter(TestFinished.class::isInstance).count(), "Test should finish under JUNIT5 fallback runner");
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count(), "Test should not fail");
  }

  @Test
  public void testRunnerIgnoresJUnit6FromRuntimeScopeOnlyLib() throws Exception {
    Collection<File> junit6Files =
      getRepoManager().resolveDependency("org.junit.jupiter", "junit-jupiter-api", "6.0.0", false, List.of());

    VirtualFileSystem localFileSystem = StandardFileSystems.local();
    JarFileSystem jarFileSystem = JarFileSystem.getInstance();
    List<@NotNull String> classesUrls = junit6Files.stream().map(file -> localFileSystem.findFileByPath(file.getAbsolutePath()))
      .map(jarFileSystem::getJarRootForLocalFile)
      .map(VirtualFile::getUrl).toList();

    ModuleRootModificationUtil.addModuleLibrary(myFixture.getModule(), "junit6-runtime-only", classesUrls, List.of(), DependencyScope.RUNTIME);
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());

    // Package-level run must select -junit5, not -junit6
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("org.example"));
    assertNotNull(aPackage, "Package org.example not found");
    JUnitConfiguration configuration = myFixture.createConfiguration(aPackage);
    configuration.getConfigurationModule().setModule(myFixture.getModule());
    ProcessOutput output = doStartTestsProcess(configuration);
    assertTrue(output.sys.toString().contains("-junit5"), "Expected -junit5 in output, but got: " + output.sys);
  }

  private static void replaceJUnitVersion(@NotNull JavaParameters parameters, @NotNull String version) {
    ParametersList list = parameters.getProgramParametersList();
    for (int i = 0; i < list.getParametersCount(); i++) {
      if (list.get(i).startsWith("-junit")) {
        list.set(i, version);
        break;
      }
    }
    if (version.equals(JUnitStarter.JUNIT6_PARAMETER)) {
      List<String> path = parameters.getClassPath().getPathList();
      path.stream().filter(s -> s.contains("junit-v5-rt")).findFirst()
        .map(s -> s.replace("junit-v5-rt", "junit-v6-rt").replace("junit5_rt", "junit6_rt"))
        .ifPresent(s -> {
          parameters.getClassPath().add(s);
        });
    }
  }
}
