// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.testframework.TestSearchScope;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.rt.execution.junit.RepeatCount;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestApplicationManager;
import com.intellij.testFramework.TestDataProvider;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.BaseTestMessage;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestIgnored;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnit5IntegrationTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/mixed45Project"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private static void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    String contentRoot = f.getTestContentRoot();
    ModuleRootModificationUtil.updateModel(f.getModule(),
                                           model -> model.addContentEntry(contentRoot).addSourceFolder(contentRoot + "/test1", true));
    final ArtifactRepositoryManager repoManager = getRepoManager();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.8.1"), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit", "junit", "4.12"), repoManager);
  }

  @Test
  public void testRunPackage() throws Exception {
    RunConfiguration configuration = createRunPackageConfiguration("mixed");
    ProcessOutput processOutput = doStartTestsProcess(configuration);
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertSize(4, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
  }

  @Test
  public void testSelectedMethods() throws Exception {
    final TestApplicationManager testApplication = TestApplicationManager.getInstance();
    try {
      JavaPsiFacade psiFacade = JavaPsiFacade.getInstance(myFixture.getProject());
      GlobalSearchScope scope = GlobalSearchScope.projectScope(myFixture.getProject());
      PsiElement[] elements = ReadAction.computeBlocking(() -> new PsiElement[]{
        psiFacade.findClass("mixed.v5.MyTest5", scope).getMethods()[0],
        psiFacade.findClass("mixed.v4.MyTest4", scope).getMethods()[0]
      });
      testApplication.setDataProvider(new TestDataProvider(myFixture.getProject()) {
        @Override
        public Object getData(@NotNull @NonNls String dataId) {
          if (PlatformCoreDataKeys.PSI_ELEMENT_ARRAY.is(dataId)) {
            return elements;
          }
          return super.getData(dataId);
        }
      });
      DataContext dataContext = SimpleDataContext.builder()
        .add(PlatformCoreDataKeys.PSI_ELEMENT_ARRAY, elements)
        .add(CommonDataKeys.PROJECT, myFixture.getProject())
        .build();
      ConfigurationContext fromContext = ReadAction.computeBlocking(() -> ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN));
      assertNotNull(fromContext);

      RunConfiguration configuration = ReadAction.computeBlocking(() -> fromContext.getConfiguration()).getConfiguration();
      assertNotNull(configuration);

      ProcessOutput processOutput = doStartTestsProcess(configuration);

      assertTrue(processOutput.sys.toString().contains("-junit5"));
      //assertEquals(List.of(), err); // commented due unavoidable messages from JUnit engine: WARNING: Method 'public void mixed.v4.MyTest4.singleMethodTest()' could not be resolved
      assertEquals(List.of(), processOutput.out);
      assertSize(2, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
      TestFailed firstFailure = (TestFailed)ContainerUtil.find(processOutput.messages, TestFailed.class::isInstance);
      assertNotNull(firstFailure);
      String id = firstFailure.getAttributes().get("id");
      assertNotNull(id);
      assertTrue(id.contains("v5"), "First failure: " + id);
    }
    finally {
      testApplication.setDataProvider(null);
    }
  }

  @Test
  public void testPatternConfiguration() throws Exception {
    final TestApplicationManager testApplication = TestApplicationManager.getInstance();
    try {
      JUnitConfiguration configuration = new JUnitConfiguration("pattern", myFixture.getProject());
      JUnitConfiguration.Data data = configuration.getPersistentData();
      data.TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
      LinkedHashSet<String> pattern = new LinkedHashSet<>();
      pattern.add(".*MyTest.*");
      data.setPatterns(pattern);
      data.setScope(TestSearchScope.WHOLE_PROJECT);

      ProcessOutput processOutput = doStartTestsProcess(configuration);

      assertTrue(processOutput.sys.toString().contains("-junit5"));
      assertEquals(List.of(), processOutput.out);
      assertSize(4, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance));
      assertSize(4, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
    }
    finally {
      testApplication.setDataProvider(null);
    }
  }

  @Test
  public void testJUnit4MethodRunWithJUnit4Runner() throws Exception {
    PsiClass testClass = findProjectClass("mixed.v4.MyTest4");
    assertNotNull(testClass);
    RunConfiguration configuration = myFixture.createConfiguration(ReadAction.computeBlocking(() -> testClass.getMethods()[0]));
    assertInstanceOf(JUnitConfiguration.class, configuration);
    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    //check running with junit 4
    assertTrue(systemOutput.contains("-junit4"));
    assertFalse(systemOutput.contains("-junit5"));

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertSize(1, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
  }

  @Test
  public void testNestedClassInAbstractOuterSingleInheritorMethod() throws Exception {
    JUnitConfiguration configuration = new JUnitConfiguration("name", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.MAIN_CLASS_NAME = "nested.FirstConcreteTest$NestedTests";
    data.METHOD_NAME = "myTest";
    data.TEST_OBJECT = JUnitConfiguration.TEST_METHOD;
    configuration.setModule(myFixture.getModule());

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertTrue(systemOutput.contains("-junit5"));

    assertEquals("The FirstConcreteTest was run!", StringUtil.join(processOutput.out, ""));
    assertEquals(List.of(), processOutput.err);
    assertEquals(1, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance).size(), systemOutput);
  }
  
  @Test
  public void testNestedClassInAbstractOuterSingleClass() throws Exception {
    JUnitConfiguration configuration = new JUnitConfiguration("name", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.MAIN_CLASS_NAME = "nested.FirstConcreteTest$NestedTests";
    data.TEST_OBJECT = JUnitConfiguration.TEST_CLASS;
    configuration.setModule(myFixture.getModule());

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertTrue(systemOutput.contains("-junit5"));

    assertEquals("The FirstConcreteTest was run!Method myTest1 of FirstConcreteTest was run!", StringUtil.join(processOutput.out, ""));
    assertEquals(List.of(), processOutput.err);
    assertEquals(2, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance).size(), systemOutput);
  }
  
  @Test
  public void testNestedClassInAbstractOuterPatternWithInheritorMethod() throws Exception {
    JUnitConfiguration configuration = new JUnitConfiguration("name", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    LinkedHashSet<@NlsSafe String> pattern = new LinkedHashSet<>();
    data.setPatterns(pattern);
    pattern.add("nested.FirstConcreteTest$NestedTests,myTest");
    pattern.add("nested.SecondConcreteTest$NestedTests,myTest");
    data.TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.setModule(myFixture.getModule());

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertTrue(systemOutput.contains("-junit5"));

    assertEquals("The FirstConcreteTest was run!The SecondConcreteTest was run!", StringUtil.join(processOutput.out, ""));
    assertEquals(List.of(), processOutput.err);
    assertEquals(2, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance).size(), systemOutput);
  }

  @Test
  public void testNestedClassInAbstractOuterPatternClasses() throws Exception {
    JUnitConfiguration configuration = new JUnitConfiguration("name", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    LinkedHashSet<@NlsSafe String> pattern = new LinkedHashSet<>();
    data.setPatterns(pattern);
    pattern.add("nested.FirstConcreteTest$NestedTests");
    pattern.add("nested.SecondConcreteTest$NestedTests");
    data.TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.setModule(myFixture.getModule());

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertTrue(systemOutput.contains("-junit5"));

    assertEquals("The FirstConcreteTest was run!" +
                 "Method myTest1 of FirstConcreteTest was run!" +
                 "The SecondConcreteTest was run!" +
                 "Method myTest1 of SecondConcreteTest was run!", StringUtil.join(processOutput.out, ""));
    assertEquals(List.of(), processOutput.err);
    assertEquals(4, ContainerUtil.filter(processOutput.messages, TestStarted.class::isInstance).size(), systemOutput);
  }


  @Test
  public void testRunClass() throws Exception {
    PsiClass aClass = findProjectClass("mixed.v5.MyTest5");
    RunConfiguration configuration = myFixture.createConfiguration(aClass);

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertSize(1, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
    assertTrue(systemOutput.contains("-junit5"));
  }

  @Test
  public void testRunClassRepeatedTwice() throws Exception {
    PsiClass aClass = findProjectClass("mixed.v5.MyTest5");
    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ((JUnitConfiguration)configuration).setRepeatMode(RepeatCount.N);
    ((JUnitConfiguration)configuration).setRepeatCount(2);


    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertSize(2, ContainerUtil.filter(processOutput.messages, TestFailed.class::isInstance));
    assertTrue(systemOutput.contains("-junit5"));
  }

  @Test
  public void testIgnoreDisabledTestClass() throws Exception {
    RunConfiguration configuration = createRunPackageConfiguration("disabled");
    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertEquals(List.of(), processOutput.out);
    //ensure warning is ignored if started on java 11
    processOutput.err.remove("Warning: Nashorn engine is planned to be removed from a future JDK release");
    assertEquals(List.of(), processOutput.err);
    List<TestIgnored> ignoredTests = processOutput.messages.stream()
      .filter(TestIgnored.class::isInstance)
      .map(TestIgnored.class::cast)
      .filter(test -> test.getIgnoreComment().equals("Class disabled"))
      .collect(Collectors.toList());
    assertSize(2, ignoredTests); // each method from class reported
  }

  @Test
  public void testDirectory() throws Exception {
    RunConfiguration configuration = createRunDirectoryConfiguration("mixed.dir5");
    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertEquals(1, processOutput.messages.stream().filter(TestStarted.class::isInstance).count());

  }

  public void _testRunSpecificDisabledTestClass() throws Exception {
    PsiClass aClass = findProjectClass("disabled.DisabledClass");
    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    // not disabled method should be executed, assuming only start/finish events
    assertSize(2, processOutput.messages.stream()
      .filter(BaseTestMessage.class::isInstance)
      .map(BaseTestMessage.class::cast)
      .filter(message -> message.getTestName().equals("testShouldBeExecuted()"))
      .collect(Collectors.toList()));
    // disabled test method should be Ignored
    List<TestIgnored> ignoredTests = processOutput.messages.stream()
      .filter(TestIgnored.class::isInstance)
      .map(TestIgnored.class::cast)
      .collect(Collectors.toList());
    assertSize(1, ignoredTests);
    assertEquals("testDisabledMethod()", ignoredTests.getFirst().getTestName());
  }

  @Test
  public void testIgnoreDisabledTestMethod() throws Exception {
    PsiClass aClass = findProjectClass("disabled.DisabledMethod");
    RunConfiguration configuration = myFixture.createConfiguration(aClass);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    List<TestIgnored> ignoredTests = processOutput.messages.stream()
      .filter(TestIgnored.class::isInstance)
      .map(TestIgnored.class::cast)
      .collect(Collectors.toList());
    assertSize(1, ignoredTests);
    assertEquals("testDisabledMethod()", ignoredTests.getFirst().getTestName());
    assertEquals("Method disabled", ignoredTests.getFirst().getIgnoreComment());
  }

  @Test
  public void testRunSpecificDisabledMethod() throws Exception {
    PsiMethod aMethod = ReadAction.computeBlocking(() -> findProjectClass("disabled.DisabledMethod").findMethodsByName("testDisabledMethod", false)[0]);
    RunConfiguration configuration = myFixture.createConfiguration(aMethod);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertNoIgnored(processOutput);

    //assuming only suiteTreeNode/start/finish events
    assertSize(3, ContainerUtil.filter(processOutput.messages, m -> m.getAttributes().getOrDefault("name", "").equals("testDisabledMethod()")));
  }

  @Test
  public void testRunSpecificDisabledIfMethod() throws Exception {
    PsiClass aClass = findProjectClass("disabled.DisabledMethodIf");

    PsiMethod aMethod = ReadAction.computeBlocking(() -> aClass.findMethodsByName("testDisabledMethod", false)[0]);

    RunConfiguration configurationForMethod = myFixture.createConfiguration(aMethod);
    RunConfiguration configurationForClass = myFixture.createConfiguration(aClass);

    ProcessOutput processOutputClass = doStartTestsProcess(configurationForClass);
    ProcessOutput processOutputMethod = doStartTestsProcess(configurationForMethod);

    List<TestIgnored> ignoredTests = processOutputClass.messages.stream()
      .filter(TestIgnored.class::isInstance)
      .map(TestIgnored.class::cast)
      .collect(Collectors.toList());
    assertSize(1, ignoredTests);

    processOutputMethod.err.remove("Warning: Nashorn engine is planned to be removed from a future JDK release");
    assertNoIgnored(processOutputMethod);

    //assuming only suiteTreeNode/start/ignore/finish events
    assertSize(4, ContainerUtil
      .filter(processOutputClass.messages, m -> m.getAttributes().getOrDefault("name", "").equals("testDisabledMethod()")));

    //assuming only suiteTreeNode/start/finish events
    assertSize(3, ContainerUtil
      .filter(processOutputMethod.messages, m -> m.getAttributes().getOrDefault("name", "").equals("testDisabledMethod()")));
  }

  @Test
  public void testRunSpecificDisabledMethodByCondition() throws Exception {
    PsiMethod aMethod = ReadAction.computeBlocking(() -> findProjectClass("disabled.DisabledConditionalMethod").findMethodsByName("testDisabledMethod", false)[0]);
    RunConfiguration configuration = myFixture.createConfiguration(aMethod);

    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertNoIgnored(processOutput);

    //assuming only suiteTreeNode/start/failed(no String to inject)/finish events
    assertSize(4, ContainerUtil
      .filter(processOutput.messages, m -> m.getAttributes().getOrDefault("name", "").equals("testDisabledMethod(String)")));
  }

  private static void assertNoIgnored(ProcessOutput processOutput) {
    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);
    assertSize(0, processOutput.messages.stream().filter(TestIgnored.class::isInstance).map(TestIgnored.class::cast)
      .collect(Collectors.toList()));
  }

  @NotNull
  public RunConfiguration createRunPackageConfiguration(final String packageName) {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage(packageName));
    assertNotNull(aPackage);
    RunConfiguration configuration = myFixture.createConfiguration(aPackage);
    assertInstanceOf(JUnitConfiguration.class, configuration);
    return configuration;
  }

  @NotNull
  public RunConfiguration createRunDirectoryConfiguration(final String packageName) {
    PsiPackage aPackage = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage(packageName));
    assertNotNull(aPackage);
    PsiDirectory[] directories =
      ReadAction.computeBlocking(() -> aPackage.getDirectories(GlobalSearchScope.moduleTestsWithDependentsScope(myFixture.getModule())));
    assertTrue(directories.length > 0);
    JUnitConfiguration configuration = new JUnitConfiguration("dir", myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.TEST_OBJECT = JUnitConfiguration.TEST_DIRECTORY;
    data.setDirName(directories[0].getVirtualFile().getPath());
    configuration.setModule(ReadAction.computeBlocking(() -> ModuleUtilCore.findModuleForPsiElement(directories[0])));
    return configuration;
  }

  private PsiClass findProjectClass(String qualifiedName) {
    return ReadAction.computeBlocking(
      () -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass(qualifiedName, GlobalSearchScope.projectScope(myFixture.getProject())));
  }

  private static void assertSize(int expectedSize, Collection<?> collection) {
    assertEquals(expectedSize, collection.size(), collection.toString());
  }
}
