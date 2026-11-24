// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testng.integration;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.actions.ConfigurationFromContext;
import com.intellij.execution.actions.RunConfigurationProducer;
import com.intellij.execution.testframework.AbstractJavaTestConfigurationProducer;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.LanguageLevelModuleExtension;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPackage;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.theoryinpractice.testng.configuration.AbstractTestNGPackageConfigurationProducer;
import com.theoryinpractice.testng.configuration.TestNGConfiguration;
import com.theoryinpractice.testng.model.TestData;
import com.theoryinpractice.testng.model.TestType;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.execution.testframework.TestSearchScope.SINGLE_MODULE;
import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class TestNGModuleInfoIntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(_ -> VfsUtilCore
        .pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/testng_rt/tests/testData/integration/forkProjectWithModuleInfoTestNG"))
      .withLanguageLevel(LanguageLevel.JDK_11)
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    final ArtifactRepositoryManager repoManager = getRepoManager();

    String contentUrl = f.getTestContentRoot();
    ModuleRootModificationUtil.updateModel(f.getModule(), model -> {
      ContentEntry contentEntry = model.addContentEntry(contentUrl);
      contentEntry.addSourceFolder(contentUrl + "/source", false);
      model.getModuleExtension(LanguageLevelModuleExtension.class);
    });

    JpsMavenRepositoryLibraryDescriptor testNGLib =
      new JpsMavenRepositoryLibraryDescriptor("org.testng", "testng", "6.8");
    addMavenLibs(f.getModule(), testNGLib, repoManager);
  }

  @Test
  public void testModuleInfoInSourceRoot() throws ExecutionException {
    PsiPackage defaultPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("p"));
    final MapDataContext dataContext = new MapDataContext();
    dataContext.put("myModule", myFixture.getModule());
    TestNGConfiguration configuration =
      createTestNGConfiguration(defaultPackage, AbstractTestNGPackageConfigurationProducer.class, dataContext);
    configuration.setUseModulePath(true);
    configuration.setWorkingDirectory("$MODULE_WORKING_DIR$");
    configuration.setSearchScope(SINGLE_MODULE);
    TestData dataTNG = configuration.getPersistantData();
    dataTNG.TEST_OBJECT = new String(TestType.PACKAGE.getType());
    final ProcessOutput output = doStartTestsProcess(configuration);
    assertTrue(output.sys.toString().contains("testng"));
    List<ServiceMessage> started = ContainerUtil.filter(output.messages, TestStarted.class::isInstance);
    assertEquals(2, started.size(), started.toString());
    assertEquals(List.of(), output.err);
  }

  public TestNGConfiguration createTestNGConfiguration(@NotNull PsiElement psiElement,
                                                       @NotNull Class<? extends AbstractJavaTestConfigurationProducer<?>> producerClass,
                                                       @NotNull MapDataContext dataContext) {
    ConfigurationContext context = myFixture.createContext(psiElement, dataContext);
    RunConfigurationProducer<?> producer = RunConfigurationProducer.getInstance(producerClass);
    ConfigurationFromContext fromContext = ReadAction.computeBlocking(() -> producer.createConfigurationFromContext(context));
    assertThat(fromContext).isNotNull();
    return (TestNGConfiguration)fromContext.getConfiguration();
  }
}
