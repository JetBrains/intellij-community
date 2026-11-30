// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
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
@ParameterizedClass(name = "{0}", quoteTextArguments = false)
@MethodSource("data")
public class JUnit4IntegrationTest {

  public static final String CLASS_NAME = "a.Test1";
  private static final String METHOD_NAME = "simple";
  
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(ConfigurationTestFixture.Options.configuration());
  private ConfigurationTestFixture myFixture;

  public static Collection<Object[]> data() {
    return Arrays.asList(createParams("4.12"),
                         createParams("4.11"),
                         createParams("4.10"),
                         createParams("4.9"),
                         createParams("4.8.2"),
                         createParams("4.5"),
                         createParams("4.4")
    );
  }

  private static Object[] createParams(final String version) {
    return new Object[]{version};
  }

  @Parameter
  public String myJUnitVersion;

  @BeforeEach
  void before(TestInfo testInfo) throws Exception {
    myFixture = fixture.get();
    Module module = myFixture.createEmptyModule();
    String methodName = testInfo.getTestMethod().orElseThrow().getName();
    var testDataRoot = BazelTestUtil.isUnderBazelTest()
                       ? BazelTestUtil.getFileFromBazelRuntime("@community//plugins/junit_rt_tests:testData/integration")
                       : Path.of(PlatformTestUtil.getCommunityPath(), "plugins/junit_rt_tests/testData/integration");
    String testDataUrl = VfsUtilCore.pathToUrl(testDataRoot.resolve(methodName).toString());

    addMavenLibs(module, new JpsMavenRepositoryLibraryDescriptor("junit", "junit", myJUnitVersion), getRepoManager());

    Sdk jdk = JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk, myFixture.getTestRootDisposable()));
    ModuleRootModificationUtil.setModuleSdk(module, jdk);
    ModuleRootModificationUtil.updateModel(module, model -> {
      ContentEntry contentEntry = model.addContentEntry(testDataUrl);
      contentEntry.addSourceFolder(testDataUrl + "/test", true);
      CompilerModuleExtension moduleExtension = model.getModuleExtension(CompilerModuleExtension.class);
      moduleExtension.inheritCompilerOutputPath(false);
      moduleExtension.setCompilerOutputPathForTests(testDataUrl + "/out");
    });
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
  }

  @AfterEach
  void after() {
    JavaAwareProjectJdkTableImpl.removeInternalJdkInTests();
  }

  @Test
  public void ignoredTestMethod() throws ExecutionException {
    ProcessOutput processOutput = doStartProcess();
    String testOutput = processOutput.out.toString();
    assertEquals(List.of(), processOutput.err);
    switch (myJUnitVersion) {
      case "4.4", "4.5" -> {
        //shouldn't work for old versions
      }
      default -> {
        assertTrue(testOutput.contains("Test1"), testOutput);
        for (ServiceMessage message : processOutput.messages) {
          assertFalse(message.toString().contains("Ignored"));
        }
      }
    }
  }

  @Test
  public void extendsTestCase() throws ExecutionException {
    if (myJUnitVersion.equals("4.4")) {
      return; //runner doesn't exist
    }
    ProcessOutput output = doStartProcess();
    assertEquals(List.of(), output.err);
    assertFalse(ContainerUtil.exists(output.messages, m -> m instanceof TestFailed));
  }

  private ProcessOutput doStartProcess() throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    assertNotNull(psiClass);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, false)[0]);
    JUnitConfiguration configuration = myFixture.createConfiguration(testMethod);
    return doStartTestsProcess(configuration);
  }
}
