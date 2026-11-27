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
import com.intellij.openapi.roots.LanguageLevelModuleExtension;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

//RUN ON JAVA 11 ONLY
@TestApplication
public class JUnitForkWithModuleInfoIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/forkProjectWithModuleInfo"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  private Module myModule2;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();

    final ArtifactRepositoryManager repoManager = getRepoManager();
    myModule2 = f.createEmptyModule();

    Sdk jdk = JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk, f.getTestRootDisposable()));
    ModuleRootModificationUtil.setModuleSdk(myModule2, jdk);
    String contentUrl = f.getTestContentRoot() + "/module2";
    boolean withDependency = f.getTestName(false).endsWith("WithDependency");
    ModuleRootModificationUtil.updateModel(myModule2, model -> {
      ContentEntry contentEntry = model.addContentEntry(contentUrl);
      contentEntry.addSourceFolder(contentUrl + "/test", true);
      //add dependency between modules
      if (withDependency) {
        model.addModuleOrderEntry(f.getModule());
      }
      model.getModuleExtension(LanguageLevelModuleExtension.class).setLanguageLevel(LanguageLevel.JDK_11);
    });

    ModuleRootModificationUtil.updateModel(f.getModule(), model -> {
      model.getModuleExtension(LanguageLevelModuleExtension.class).setLanguageLevel(LanguageLevel.JDK_11);
    });

    JpsMavenRepositoryLibraryDescriptor junit5Lib =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.5.2");
    addMavenLibs(f.getModule(), junit5Lib, repoManager);
    addMavenLibs(myModule2, junit5Lib, repoManager);
  }

  @Test
  public void testForkPerModuleForModuleInfoInTestRoot() throws ExecutionException {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("p"));
    assertNotNull(aPackage);
    RunConfiguration runConfiguration = myFixture.createConfiguration(aPackage);
    final JUnitConfiguration configuration = assertInstanceOf(JUnitConfiguration.class, runConfiguration);
    configuration.setWorkingDirectory("$MODULE_WORKING_DIR$");
    configuration.setSearchScope(TestSearchScope.WHOLE_PROJECT);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertStartedEvents(3, processOutput);
  }

  private static void assertStartedEvents(int size, ProcessOutput processOutput) {
    assertEquals(size, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance).size(),
                 "error output" + processOutput.err.toString() + "\n commandline: " + processOutput.sys.toString());
  }

  @Test
  public void testForkPerModuleForModuleInfoInTestRootInModuleWithDependency() throws ExecutionException {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("p"));
    assertNotNull(aPackage);
    RunConfiguration runConfiguration = myFixture.createConfiguration(aPackage);
    final JUnitConfiguration configuration = assertInstanceOf(JUnitConfiguration.class, runConfiguration);
    configuration.setWorkingDirectory("$MODULE_WORKING_DIR$");
    configuration.setSearchScope(TestSearchScope.MODULE_WITH_DEPENDENCIES);
    configuration.setModule(myModule2);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertStartedEvents(2, processOutput);
  }

  @Test
  public void testForkPerMethodForModuleInfoInTestRoot() throws ExecutionException {
    PsiClass aClass = ReadAction.computeBlocking(
      () -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("p.MyTest1", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    RunConfiguration runConfiguration = myFixture.createConfiguration(aClass);
    final JUnitConfiguration configuration = assertInstanceOf(JUnitConfiguration.class, runConfiguration);
    configuration.setForkMode(JUnitConfiguration.FORK_METHOD);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.sys.toString().contains("-junit5"));
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertStartedEvents(2, processOutput);
  }
}
