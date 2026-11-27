// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.testframework.TestSearchScope;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiPackage;
import com.intellij.rt.execution.junit.RepeatCount;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnitForkIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/forkProject"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();

    final ArtifactRepositoryManager repoManager = getRepoManager();
    Module module2 = f.createEmptyModule();

    Sdk jdk = JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk, f.getTestRootDisposable()));
    ModuleRootModificationUtil.setModuleSdk(module2, jdk);
    String contentUrl = f.getTestContentRoot() + "/module2";
    boolean withDependency = f.getTestName(false).endsWith("WithDependency");
    ModuleRootModificationUtil.updateModel(module2, model -> {
      ContentEntry contentEntry = model.addContentEntry(contentUrl);
      contentEntry.addSourceFolder(contentUrl + "/test", true);
      //add dependency between modules
      if (withDependency) {
        model.addModuleOrderEntry(f.getModule());
      }
    });

    JpsMavenRepositoryLibraryDescriptor junit4Lib =
      new JpsMavenRepositoryLibraryDescriptor("junit", "junit", "4.12");
    addMavenLibs(f.getModule(), junit4Lib, repoManager);
    addMavenLibs(module2, junit4Lib, repoManager);

    JpsMavenRepositoryLibraryDescriptor junit5Lib =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.3.0");
    addMavenLibs(f.getModule(), junit5Lib, repoManager);
    addMavenLibs(module2, junit5Lib, repoManager);
  }

  @Test
  public void testForkPerModule() throws ExecutionException {
    doTestForkPerModule(createRunPackageConfiguration("junit4"));
  }

  @Test
  public void testForkPerModuleWithDependency() throws ExecutionException {
    doTestForkPerModule(createRunPackageConfiguration("junit4"));
  }
  
  @Test
  public void testForkPerModuleWithDependencyAndSameClasses() throws ExecutionException {
    doTestForkPerModule(createRunPackageConfiguration("sameClass"));
  }

  @Test
  public void testForkPatternPerModuleWithDependency() throws ExecutionException {
    JUnitConfiguration configuration = new JUnitConfiguration("pattern", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    LinkedHashSet<String> pattern = new LinkedHashSet<>();
    pattern.add(".*MyTest.*");
    data.setPatterns(pattern);
    doTestForkPerModule(configuration);
  }

  private static void doTestForkPerModule(final JUnitConfiguration configuration) throws ExecutionException {
    configuration.setWorkingDirectory("$MODULE_WORKING_DIR$");
    configuration.setSearchScope(TestSearchScope.WHOLE_PROJECT);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertSize(2, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
  }

  @Test
  public void testForkPerClassOnTwoEngines() throws ExecutionException {
    final JUnitConfiguration configuration = createRunPackageConfiguration("klass");
    configuration.setSearchScope(TestSearchScope.SINGLE_MODULE);
    configuration.setModule(myFixture.getModule());
    configuration.setForkMode(JUnitConfiguration.FORK_KLASS);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertSize(2, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance));
  }

  @Test
  public void testForkPerClassOnTwoEnginesWithRepeat() throws ExecutionException {
    final JUnitConfiguration configuration = createRunPackageConfiguration("klass");
    configuration.setSearchScope(TestSearchScope.SINGLE_MODULE);
    configuration.setModule(myFixture.getModule());
    configuration.setForkMode(JUnitConfiguration.FORK_KLASS);

    configuration.setRepeatCount(2);
    configuration.setRepeatMode(RepeatCount.N);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertSize(4, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance));
  }

  @Test
  public void testForkPerClassOnRepeat() throws ExecutionException {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("klass"));
    assertNotNull(aPackage);
    JUnitConfiguration configuration = myFixture.createConfiguration(aPackage);
    configuration.setModule(myFixture.getModule());
    configuration.setForkMode(JUnitConfiguration.FORK_KLASS);
    configuration.setRepeatCount(2);
    configuration.setRepeatMode(RepeatCount.N);
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.TEST_OBJECT = JUnitConfiguration.TEST_CLASS;
    data.MAIN_CLASS_NAME = "klass.MyTest5";

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertSize(2, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance));
  }

  @NotNull
  private JUnitConfiguration createRunPackageConfiguration(final String packageName) {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage(packageName));
    assertNotNull(aPackage);
    RunConfiguration configuration = myFixture.createConfiguration(aPackage);
    assertInstanceOf(JUnitConfiguration.class, configuration);
    return (JUnitConfiguration)configuration;
  }

  private static void assertSize(int expectedSize, Collection<?> collection) {
    assertEquals(expectedSize, collection.size(), collection.toString());
  }
}
