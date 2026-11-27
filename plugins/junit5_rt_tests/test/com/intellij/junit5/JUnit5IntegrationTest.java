// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit5;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.junit.JUnitParameterCollector;
import com.intellij.execution.junit.JUnitParameterCollector.Parameter;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.rt.execution.junit.RepeatCount;
import com.intellij.rt.junit.JUnitStarter;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestFailed;
import jetbrains.buildServer.messages.serviceMessages.TestFinished;
import jetbrains.buildServer.messages.serviceMessages.TestIgnored;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import jetbrains.buildServer.messages.serviceMessages.TestSuiteStarted;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static com.intellij.junit5.JUnitRtConstants.JUNIT5_PLATFORM_VERSION;
import static com.intellij.junit5.JUnitRtConstants.JUNIT5_VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnit5IntegrationTest {

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(_ -> VfsUtilCore.pathToUrl(JUnitTestData.getTestDataPath() + "/integration/junit5Project"))
      .withTestProjectJdk(() -> IdeaTestUtil.getMockJdk17())
      .withLanguageLevel(LanguageLevel.JDK_17)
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
    final ArtifactRepositoryManager repoManager = getRepoManager();

    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", JUNIT5_VERSION), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-params", JUNIT5_VERSION), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-suite-api", JUNIT5_PLATFORM_VERSION),
                 repoManager);
  }

  @Test
  public void testConditionalExecution() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("conditional.ConditionalTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    assertNotNull(configuration, "Run configuration is null");
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTestsStarted(output, "enabled()", "disabled()");
    assertTestsFinished(output, "enabled()", "disabled()");
    assertTestsIgnored(output, "disabled()");
  }

  @Test
  public void testInterfaceDynamicTestsDemo() throws Exception {
    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("dynamicTests.A", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    List<ServiceMessage> messages = output.messages;

    var testNames = messages.stream().filter(TestStarted.class::isInstance).map(m -> m.getAttributes().get("name")).toList();

    assertEquals(7, testNames.size());
    assertEquals(7, messages.stream().filter(TestFinished.class::isInstance).count());
    assertTestsFailed(output, "false", "false");
    assertEquals(4, testNames.stream().filter(name -> name.contains("true")).count());
  }

  @Test
  public void testMetaAnnotationDiscoveryAndExecution() throws Exception {
    PsiClass testClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("metaAnnotation.MetaAnnotationTest", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    List<ServiceMessage> messages = output.messages;
    assertEquals(7, messages.stream().filter(TestFinished.class::isInstance).count());
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count());

    assertTestsStarted(output, "integrationTest()", "Retry 1/3", "Retry 2/3", "Retry 3/3", "Retry 1/3", "Retry 2/3", "Retry 3/3");
    assertTestSuitesStarted(output, "retryTest()", "combinedTest()");
  }

  @Test
  public void testMetaAnnotationSuiteDiscoveryAndExecution() throws Exception {
    PsiClass testClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("metaAnnotation.IntegrationTestSuite", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    List<ServiceMessage> messages = output.messages;
    assertEquals(7, messages.stream().filter(TestStarted.class::isInstance).count());
    assertEquals(7, messages.stream().filter(TestFinished.class::isInstance).count());
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count());

    assertTestsStarted(output, "integrationTest()", "Retry 1/3", "Retry 2/3", "Retry 3/3", "integrationTest()", "nestedIntegrationTest()",
                       "testWithoutIntegrationTagTest()");
    assertTestSuitesStarted(output, "Meta-annotation demonstration", "NestedIntegrationTests", "combinedTest()");
  }

  @Test
  public void testSuiteExecution() throws Exception {
    PsiClass testClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("testSuite.TestSuite", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test suite class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    assertTestsStarted(output, "executed()", "test1()", "test1()", "test2()");
    assertTestsFinished(output, "executed()", "test1()", "test1()", "test2()");
    assertTestsFailed(output, "test2()");

    assertTestSuitesStarted(output, "RecordSuiteTest", "SecondSuiteTest", "SuiteTest");
  }

  @Test
  public void testDisabledTests() throws Exception {
    PsiClass aClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.DisabledTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.out);
    assertEquals(List.of(), output.err);
    List<ServiceMessage> messages = output.messages;

    assertTestsStarted(output, "testWillBeExecuted()", "testWillBeSkipped()", "testInNestedClassWillBeSkipped()");
    assertTestsFinished(output, "testWillBeExecuted()", "testWillBeSkipped()", "testInNestedClassWillBeSkipped()");
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count());
    assertTestsIgnored(output, "testWillBeSkipped()", "testInNestedClassWillBeSkipped()");
  }

  @Test
  public void testDisplayNames() throws Exception {
    PsiClass fragmentClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.DisplayNameGenerators", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(fragmentClass, "Test class not found");

    RunConfiguration fragmentConfig = myFixture.createConfiguration(fragmentClass);
    ProcessOutput fragmentOutput = doStartTestsProcess(fragmentConfig);

    assertEquals(List.of(), fragmentOutput.err);
    assertTrue(fragmentOutput.sys.toString().contains("-junit5"), "Should use JUnit 5");

    assertEquals(8, fragmentOutput.messages.stream().filter(TestStarted.class::isInstance).count());
    assertEquals(0, fragmentOutput.messages.stream().filter(TestFailed.class::isInstance).count());
    assertEquals(8, fragmentOutput.messages.stream().filter(TestFinished.class::isInstance).count());

    assertTestSuitesStarted(fragmentOutput, "Fragment1", "Fragment1, fragment3", "Replace underscores in class",
                            "parameterized test (int)");
    assertTestsStarted(fragmentOutput, "1", "2", "3", "Fragment1, fragment2", "Display_name_with_underscores",
                       "replace underscores in method", "Parameterized test name works 1", "Parameterized test name works 2");
  }

  @Test
  public void testOrderedNestedClassesExecution() throws Exception {
    PsiClass testClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.OrderedNestedTestClassesDemo", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    assertTestsOrder(output, "test0()", "test1()", "test2()");

    assertEquals(0, output.messages.stream().filter(TestFailed.class::isInstance).count());
    assertEquals(3, output.messages.stream().filter(TestFinished.class::isInstance).count());
  }

  @Test
  public void testMethodOrderExecution() throws Exception {
    PsiClass testClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.OrderedTestsDemo", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    assertTestsOrder(output, "test1()", "test2()", "test4()");

    assertEquals(3, output.messages.stream().filter(TestFinished.class::isInstance).count());
    assertEquals(0, output.messages.stream().filter(TestFailed.class::isInstance).count());
  }

  @Test
  public void testParameterizedMethod() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.ParameterizedTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    RunConfiguration configuration = myFixture.createConfiguration(aClass);

    ProcessOutput processOutput = doStartTestsProcess(configuration);
    String systemOutput = processOutput.sys.toString(); //command line

    assertEquals(List.of(), processOutput.out);
    assertEquals(List.of(), processOutput.err);

    assertEquals(4, processOutput.messages.stream().filter(TestStarted.class::isInstance).count());
    assertEquals(4, processOutput.messages.stream().filter(TestFinished.class::isInstance).count());
    assertTrue(systemOutput.contains("-junit5"));

    assertTestsFailed(processOutput, "49 + 51 = 101");
  }

  @Test
  public void testRepeatedTests() throws Exception {
    PsiClass aClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.RepeatedTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTestsStarted(output, "repetition 1 of 3", "repetition 2 of 3", "repetition 3 of 3");
  }

  @Test
  public void testRepeatUntilFailureReportsNewNodesForEachRun() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("repeat.FailsInSecondRunTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ((JUnitConfiguration)configuration).setRepeatMode(RepeatCount.UNTIL_FAILURE);

    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    List<ServiceMessage> started = output.messages.stream().filter(TestStarted.class::isInstance).toList();
    List<String> nodeIds = ContainerUtil.map(started, m -> m.getAttributes().get("nodeId"));
    assertEquals(4, nodeIds.size());
    assertEquals(4, nodeIds.stream().distinct().count(), "the invocations of the second run need their own node ids: " + nodeIds);
    assertEquals(1, output.messages.stream().filter(TestFailed.class::isInstance).count());

    // the IDE runs one invocation by the id that JUnit knows, so each run reports the same original ids
    List<String> originalIds = ContainerUtil.map(started, m -> m.getAttributes().get("origId"));
    assertEquals(originalIds.subList(0, 2), originalIds.subList(2, 4));
    assertTrue(originalIds.get(0).startsWith("[engine:junit-jupiter]"), originalIds.toString());
    assertTrue(originalIds.get(0).endsWith("[test-template-invocation:#1]"), originalIds.toString());

    // the suite of a repetition is no node of JUnit, and its empty original id tells that to the IDE
    List<ServiceMessage> repetitions = output.messages.stream()
      .filter(m -> m instanceof TestSuiteStarted && "".equals(m.getAttributes().get("origId"))).toList();
    assertEquals(List.of("[1]", "[2]"), ContainerUtil.map(repetitions, m -> m.getAttributes().get("name")));
  }

  @Test
  public void testRepeatUntilSuccessStopsAfterSuccessfulRun() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("repeat.PassesInSecondRunTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ((JUnitConfiguration)configuration).setRepeatMode(RepeatCount.UNTIL_SUCCESS);

    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertEquals(2, output.messages.stream().filter(TestStarted.class::isInstance).count());
    assertEquals(1, output.messages.stream().filter(TestFailed.class::isInstance).count());
  }

  @Test
  public void testFactoryTests() throws Exception {
    PsiClass testClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.TestFactoryTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(testClass, "Test class not found");

    RunConfiguration configuration = myFixture.createConfiguration(testClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    assertTrue(output.sys.toString().contains("-junit5"), "Should use JUnit 5");

    List<ServiceMessage> messages = output.messages;

    assertEquals(8, messages.stream().filter(TestStarted.class::isInstance).count());

    assertTestsStarted(output, "test 1", "test 1", "test 2", "test 2", "test 3", "test 3", "1st dynamic test", "2nd dynamic test");
    assertTestSuitesStarted(output, "Container A", "Container B", "container level 2", "container level 2", "dynamicTestsWithContainers()",
                            "testsFromCollection()");
  }

  @Test
  public void testTemplateTests() throws Exception {
    PsiClass aClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.TestTemplateDemo", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertEquals(List.of(), output.err);
    List<ServiceMessage> messages = output.messages;
    assertEquals(0, messages.stream().filter(TestFailed.class::isInstance).count());
    assertTestsStarted(output, "first test 1", "second test 2");
    assertTestsFinished(output, "first test 1", "second test 2");
  }

  @Test
  public void testUnhandledException() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("various.UncaughtExceptionHandlingDemo", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertTestsStarted(output, "passes()", "failsDueToUncaughtException()");
    assertTestsFinished(output, "passes()", "failsDueToUncaughtException()");
    assertTestsFailed(output, "failsDueToUncaughtException()");
    assertEquals(List.of(), output.err);
  }

  @Test
  public void testCheckClasspath() throws ExecutionException {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("checkClasspath.CheckerTest", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);

    RunConfiguration configuration = myFixture.createConfiguration(aClass);
    ProcessOutput output = doStartTestsProcess(configuration);

    assertTestsStarted(output, "test()");
    assertTestsFinished(output, "test()");
    assertTestsFailed(output);
    assertEquals(List.of(), output.err);
  }

  @Test
  public void testCollectParameterizedDoesNotExecuteBodies() throws Exception {
    assertCollectReportsInvocationsWithoutRunningBodies("parameterized", List.of("[1] -1", "[2] 7", "[3] 0"));
  }

  @Test
  public void testCollectTestFactoryDoesNotExecuteBodies() throws Exception {
    assertCollectReportsInvocationsWithoutRunningBodies("factory", List.of("Test 1", "Test 2", "Test 3"));
  }

  /**
   * A method of a {@code @ParameterizedClass} runs once per parameter set of that class, so the runner reports its parameters that many
   * times. The IDE has to offer each of them once, running it for every parameter set, and has to offer the sets themselves for the class.
   */
  @Test
  public void testCollectParametersOfMethodOfParameterizedClass() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("collect.CollectClassParametersTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass, "Test class not found");
    PsiMethod parameterized = ReadAction.computeBlocking(() -> aClass.findMethodsByName("parameterized", false)[0]);
    RunnerAndConfigurationSettings ofMethod = getConfiguration(parameterized);
    RunnerAndConfigurationSettings ofClass = getConfiguration(aClass);
    assertNotNull(ofMethod, "Run configuration of the method is null");
    assertNotNull(ofClass, "Run configuration of the class is null");

    File marker = FileUtil.createTempFile("junit-collect-marker", ".txt", true);
    try {
      ProcessOutput output = doStartTestsProcess(ofMethod.getConfiguration(), parameters -> {
        parameters.getVMParametersList().addProperty("junit.jupiter.extensions.autodetection.enabled", "true");
        parameters.getVMParametersList().addProperty(JUnitStarter.DRY_RUN_PROPERTY, "true");
        parameters.getVMParametersList().addProperty("idea.junit.test.marker.file", marker.getAbsolutePath());
      });
      assertEquals(List.of(), output.err);
      assertEquals("", FileUtil.loadFile(marker).trim(), "test bodies must NOT run during the collect pass");

      List<String> messages = ContainerUtil.map(output.messages, ServiceMessage::asString);
      // one collector answers for one test, so the two questions over the same messages take two collectors
      List<Parameter> parametersOfMethod = new JUnitParameterCollector(ofMethod, "parameterized").parse(messages);
      assertEquals(List.of("[1] 1", "[2] -3"), ContainerUtil.map(parametersOfMethod, Parameter::displayName));
      for (Parameter parameter : parametersOfMethod) {
        assertEquals(2, parameter.ids().size(), "run for every parameter set of the class: " + parameter);
      }

      List<Parameter> parametersOfClass =
        new JUnitParameterCollector(ofClass, "CollectClassParametersTests").parse(messages);
      // exactly as jupiter presents the parameter sets of a class in the pinned version, see JUnitRtConstants
      assertEquals(List.of("[1] candidate=radar", "[2] candidate=level"),
                   ContainerUtil.map(parametersOfClass, Parameter::displayName));
    }
    finally {
      FileUtil.delete(marker);
    }
  }

  /**
   * A test of a parameterized class that has no parameters of its own still runs once per parameter set of that class. A dry run must
   * not run its body either: the fork is started to read the tree, and a test body may do anything.
   */
  @Test
  public void testDryRunOfAParameterizedClassRunsNoBody() throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("collect.CollectClassParametersTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass, "Test class not found");
    RunnerAndConfigurationSettings ofClass = getConfiguration(aClass);
    assertNotNull(ofClass, "Run configuration of the class is null");

    File marker = FileUtil.createTempFile("junit-collect-marker", ".txt", true);
    try {
      ProcessOutput output = doStartTestsProcess(ofClass.getConfiguration(), parameters -> {
        parameters.getVMParametersList().addProperty("junit.jupiter.extensions.autodetection.enabled", "true");
        parameters.getVMParametersList().addProperty(JUnitStarter.DRY_RUN_PROPERTY, "true");
        parameters.getVMParametersList().addProperty("idea.junit.test.marker.file", marker.getAbsolutePath());
      });
      assertEquals(List.of(), output.err);
      assertEquals("", FileUtil.loadFile(marker).trim(), "no test body may run during a dry run");

      List<Parameter> parametersOfClass = new JUnitParameterCollector(ofClass, "CollectClassParametersTests")
        .parse(ContainerUtil.map(output.messages, ServiceMessage::asString));
      assertEquals(List.of("[1] candidate=radar", "[2] candidate=level"), ContainerUtil.map(parametersOfClass, Parameter::displayName), "the parameter sets the IDE offers for the class");
    }
    finally {
      FileUtil.delete(marker);
    }
  }

  /**
   * Runs the given data-driven method of {@code collect.CollectParametersTests} in "collect" mode (the flags the IDE
   * injects for the "run a single parameter" feature) and verifies both halves of the contract: every invocation is
   * reported, but no test body runs — the latter proven by the test bodies appending to a marker file that must stay empty.
   */
  private void assertCollectReportsInvocationsWithoutRunningBodies(String methodName, List<String> params) throws Exception {
    PsiClass aClass =
      ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("collect.CollectParametersTests", GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass, "Test class not found");
    PsiMethod method = ReadAction.computeBlocking(() -> aClass.findMethodsByName(methodName, false)[0]);
    RunnerAndConfigurationSettings settings = getConfiguration(method);
    assertNotNull(settings, "Run configuration is null");

    File marker = FileUtil.createTempFile("junit-collect-marker", ".txt", true);
    try {
      ProcessOutput output = doStartTestsProcess(settings.getConfiguration(), parameters -> {
        parameters.getVMParametersList().addProperty("junit.jupiter.extensions.autodetection.enabled", "true");
        parameters.getVMParametersList().addProperty(JUnitStarter.DRY_RUN_PROPERTY, "true");
        parameters.getVMParametersList().addProperty("idea.junit.test.marker.file", marker.getAbsolutePath());
      });

      assertEquals(List.of(), output.err);
      List<ServiceMessage> started = output.messages.stream()
        .filter(m -> m instanceof TestStarted || m instanceof TestSuiteStarted)
        .toList();
      List<String> res = started.stream().filter(TestStarted.class::isInstance).map(m -> m.getAttributes().get("name")).toList();
      assertEquals(params, res, "all invocations should be reported during collect");
      assertEquals("", FileUtil.loadFile(marker).trim(), "test bodies must NOT run during the collect pass");

      // the IDE reads the collected tree out of these attributes, see JUnitParameterCollector
      for (ServiceMessage message : started) {
        assertNotNull(message.getAttributes().get("nodeId"), message.asString());
        assertNotNull(message.getAttributes().get("parentNodeId"), message.asString());
      }
      List<Parameter> collected = new JUnitParameterCollector(settings, methodName)
        .parse(ContainerUtil.map(output.messages, ServiceMessage::asString));
      assertEquals(params, ContainerUtil.map(collected, Parameter::displayName), "the parameters the IDE offers");
    }
    finally {
      FileUtil.delete(marker);
    }
  }

  private RunnerAndConfigurationSettings getConfiguration(PsiElement element) {
    ConfigurationContext context = myFixture.createContext(element);
    return ReadAction.computeBlocking(() -> context.getConfiguration());
  }

  private static void assertTestsStatus(ProcessOutput output, Predicate<ServiceMessage> predicate, String... testNames) {
    var actualNames = output.messages.stream().filter(predicate)
      .map(m -> m.getAttributes().get("name"))
      .collect(Collectors.toSet());
    assertEquals(ContainerUtil.newHashSet(testNames), actualNames);
  }

  private static void assertTestsStarted(ProcessOutput output, String... testNames) {
    assertTestsStatus(output, TestStarted.class::isInstance, testNames);
  }

  private static void assertTestsFinished(ProcessOutput output, String... testNames) {
    assertTestsStatus(output, TestFinished.class::isInstance, testNames);
  }

  private static void assertTestsFailed(ProcessOutput output, String... testNames) {
    assertTestsStatus(output, TestFailed.class::isInstance, testNames);
  }

  private static void assertTestsIgnored(ProcessOutput output, String... testNames) {
    assertTestsStatus(output, TestIgnored.class::isInstance, testNames);
  }

  private static void assertTestSuitesStarted(ProcessOutput output, String... suiteNames) {
    assertTestsStatus(output, TestSuiteStarted.class::isInstance, suiteNames);
  }

  private static void assertTestsOrder(ProcessOutput output, String... expectedOrder) {
    List<String> executionOrder = output.messages.stream()
      .filter(TestStarted.class::isInstance)
      .map(m -> m.getAttributes().get("name")).toList();

    assertEquals(List.of(expectedOrder), executionOrder, "execution order is wrong");
  }
}