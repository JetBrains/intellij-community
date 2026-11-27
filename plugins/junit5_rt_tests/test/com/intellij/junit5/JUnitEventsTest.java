// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit5;

import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.OSProcessUtil;
import com.intellij.idea.IJIgnore;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import jetbrains.buildServer.messages.serviceMessages.BaseTestMessage;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import jetbrains.buildServer.messages.serviceMessages.TestStarted;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcessAsync;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static com.intellij.junit5.ServiceMessageUtil.normalizedTestOutput;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Parameterized integration test that launches the same scenarios on different JUnit Jupiter runtimes.
 * The test sources and the expected TeamCity service-message output are shared; only the Maven coordinates differ.
 */
@TestApplication
@ParameterizedClass(name = "junit-jupiter-{0}", quoteTextArguments = false)
@MethodSource("data")
@SuppressWarnings("SSBasedInspection")
public class JUnitEventsTest {
  public static Collection<Object[]> data() {
    return Arrays.asList(new Object[]{JUnitRtConstants.JUNIT5_VERSION},
                         new Object[]{JUnitRtConstants.JUNIT6_VERSION});
  }

  @Parameter
  public String myJupiterVersion;

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(_ -> VfsUtilCore.pathToUrl(JUnitTestData.getTestDataPath() + "/integration/events"))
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
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", myJupiterVersion),
                 repoManager);
  }

  @Test
  public void multipleFailures() throws Exception {
    ProcessOutput output = doStartTestsProcess(createRunMethodConfiguration("com.intellij.junit.rt.testData.MyTestClass", "test1"));
    assertEquals(List.of(), output.err);

    String tests = output.messages.stream().filter(m -> m instanceof BaseTestMessage)
      .map(m -> normalizedTestOutput(m, Map.of("details", (value) -> {
        int idx = value.indexOf("\n", 2);
        return idx > 0 ? value.substring(0, idx).trim().replaceAll(":[0-9]+", ":<line>") : value;
      })))
      .collect(Collectors.joining("\n"));

    assertEquals("""
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.MyTestClass/test1' metainfo='org.junit.jupiter.api.TestReporter']
                   ##TC[testStdOut id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' out='timestamp = ##timestamp##, key1 = value1, stdout = out1|n']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='org.opentest4j.AssertionFailedError: message1 ==> ' expected='expected1' actual='actual1' details='at org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:<line>)']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='org.opentest4j.AssertionFailedError: message2 ==> ' expected='expected2|nnew line' actual='actual2|nnew line' details='at org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:<line>)']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='org.opentest4j.MultipleFailuresError: 2 errors (2 failures)...' details='at org.junit.jupiter.api.AssertAll.assertAll(AssertAll.java:<line>)']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##']""",
                 tests);
  }

  @Test
  public void containerFailure() throws Exception {
    ProcessOutput output = doStartTestsProcess(createRunMethodConfiguration("com.intellij.junit.rt.testData.MyTestClass", "brokenStream"));
    assertEquals(List.of(), output.err);

    // Expect a configuration failure
    String test = output.messages.stream().filter(BaseTestMessage.class::isInstance)
      .map(BaseTestMessage.class::cast)
      .filter(m -> m.getTestName().equals("Class Configuration"))
      .map(m -> normalizedTestOutput(m, Map.of("details", (value) -> {
        int idx = value.indexOf("\n", 2);
        return idx > 0 ? value.substring(0, idx).trim().replaceAll(":[0-9]+", ":<line>") : value;
      })))
      .collect(Collectors.joining("\n"));
    assertEquals("""
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.MyTestClass/brokenStream' metainfo='']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0' error='true' message='java.lang.IllegalStateException: broken' details='at com.intellij.junit.rt.testData.MyTestClass.brokenStream(MyTestClass.java:<line>)']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0']""",
                 test);
  }

  @Test
  public void containerDisabled() throws Exception {
    ProcessOutput output = doStartTestsProcess(createRunClassConfiguration("com.intellij.junit.rt.testData.MyTestClass"));
    assertEquals(List.of(), output.err);

    String tests = output.messages.stream().filter(m -> m instanceof BaseTestMessage)
      .map(m -> normalizedTestOutput(m, Map.of(
        "message", (_) -> "##message##",
        "details", (_) -> "##details##"
      )))
      .collect(Collectors.joining("\n"));

    assertEquals("""
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' name='disabledTest()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.MyTestClass/disabledTest' metainfo='']
                   ##TC[testIgnored id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' name='disabledTest()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' parentNodeId='0' message='##message##']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' name='disabledTest()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:disabledTest()|]' parentNodeId='0']
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.MyTestClass/test1' metainfo='org.junit.jupiter.api.TestReporter']
                   ##TC[testStdOut id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' out='timestamp = ##timestamp##, key1 = value1, stdout = out1|n']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='##message##' expected='expected1' actual='actual1' details='##details##']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='##message##' expected='expected2|nnew line' actual='actual2|nnew line' details='##details##']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##' message='##message##' details='##details##']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' name='test1(TestReporter)' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[method:test1(org.junit.jupiter.api.TestReporter)|]' parentNodeId='0' duration='##duration##']
                   ##TC[testIgnored id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStreamDisabled()|]' name='brokenStreamDisabled()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStreamDisabled()|]' parentNodeId='0' message='##message##']
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.MyTestClass/brokenStream' metainfo='']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0' error='true' message='##message##' details='##details##']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' name='Class Configuration' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.MyTestClass|]/|[test-factory:brokenStream()|]' parentNodeId='0']""",
                 tests);
  }

  @Test
  public void failWithMessage() throws Exception {
    ProcessOutput output = doStartTestsProcess(createRunClassConfiguration("com.intellij.junit.rt.testData.SimpleFailTest"));
    assertEquals(List.of(), output.err);

    String tests = output.messages.stream().filter(m -> m instanceof BaseTestMessage)
      .map(m -> normalizedTestOutput(m, Map.of("details", (value) -> {
        int idx = value.indexOf("\n", 2);
        return idx > 0 ? value.substring(0, idx).trim().replaceAll(":[0-9]+", ":<line>") : value;
      })))
      .collect(Collectors.joining("\n"));

    assertEquals("""
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' name='test1()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.SimpleFailTest/test1' metainfo='']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' name='test1()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' parentNodeId='0' duration='##duration##' message='org.opentest4j.AssertionFailedError: 123' details='at org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:<line>)']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' name='test1()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test1()|]' parentNodeId='0' duration='##duration##']
                   ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.SimpleFailTest/test2' metainfo='']
                   ##TC[testFailed id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' parentNodeId='0' duration='##duration##' message='org.opentest4j.AssertionFailedError: ' expected='123' actual='321' details='at org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:<line>)']
                   ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.SimpleFailTest|]/|[method:test2()|]' parentNodeId='0' duration='##duration##']""",
                 tests);
  }

  @Test
  public void escaping() throws Exception {
    ProcessOutput output = doStartTestsProcess(createRunMethodConfiguration("com.intellij.junit.rt.testData.AnnotationsTestClass", "test1"));
    assertEquals(List.of(), output.err);

    Map<String, TestStarted> tests = getStartedTests(output.messages);
    TestStarted started = tests.values().stream()
      .filter(t -> t.getAttributes().get("locationHint").equals("java:test://com.intellij.junit.rt.testData.AnnotationsTestClass/test1"))
      .findFirst().orElse(null);
    assertNotNull(started);
    // TeamCity service messages encode names internally; here we ensure the original display name is preserved
    assertEquals("test's method", started.getAttributes().get("name"));
  }

  @NotNull
  private RunConfiguration createRunMethodConfiguration(final String className, final String methodName) {
    PsiClass aClass = ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass(className, GlobalSearchScope.projectScope(myFixture.getProject())));
    assertNotNull(aClass);
    PsiMethod method = ReadAction.computeBlocking(() -> aClass.findMethodsByName(methodName, false)[0]);
    RunConfiguration configuration = myFixture.createConfiguration(method);
    assertInstanceOf(JUnitConfiguration.class, configuration);
    return configuration;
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

  @IJIgnore(issue = "TW-71208")
  @Test
  public void stopExecution() throws Exception {
    if (!JUnitRtConstants.JUNIT6_VERSION.equals(myJupiterVersion)) return;

    ProcessOutput output =
      doStartTestsProcessAsync(createRunClassConfiguration("com.intellij.junit.rt.testData.CancelCheckTest"), Collections.emptySet());
    OSProcessHandler process = output.process;

    {
      // tests should be started - wait for lock file path in output
      Path lock = getLock(output);

      // stop process (SIGINT)
      OSProcessUtil.terminateProcessGracefully(process.getProcess());

      // wait for shutdown hook to execute
      Thread.sleep(1000);
      unlock(lock);

      // wait finalization
      runInEdtAndWait(() -> PlatformTestUtil.dispatchAllEventsInIdeEventQueue());
      process.waitFor(10000);
      process.destroyProcess();
    }
    String tests = output.messages.stream().filter(m -> m instanceof BaseTestMessage)
      .map(m -> normalizedTestOutput(m, Map.of(
        "message", (_) -> "##message##",
        "details", (_) -> "##details##"
      ))).collect(Collectors.joining("\n"));

    assertEquals(List.of(), output.err);
    assertEquals(
      """
        ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test1()|]' name='test1()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test1()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.CancelCheckTest/test1' metainfo='']
        ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test1()|]' name='test1()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test1()|]' parentNodeId='0' duration='##duration##']
        ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.CancelCheckTest/test2' metainfo='']
        ##TC[testIgnored id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' parentNodeId='0' message='##message##']
        ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' name='test2()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test2()|]' parentNodeId='0']
        ##TC[testStarted id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' name='test3()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' parentNodeId='0' locationHint='java:test://com.intellij.junit.rt.testData.CancelCheckTest/test3' metainfo='']
        ##TC[testIgnored id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' name='test3()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' parentNodeId='0' message='##message##']
        ##TC[testFinished id='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' name='test3()' nodeId='|[engine:junit-jupiter|]/|[class:com.intellij.junit.rt.testData.CancelCheckTest|]/|[method:test3()|]' parentNodeId='0']""",
      tests);
    assertTrue(output.out.contains("finish"), "@AfterAll must finish the tests correctly");
  }

  private static void unlock(@NotNull Path lock) throws IOException {
    // unlock tests
    if (Files.exists(lock)) {
      Files.delete(lock);
    }
    else {
      fail("tests not started");
    }
  }

  private static @NotNull Path getLock(ProcessOutput output) throws InterruptedException {
    int maxIterations = 100;
    Path lock = null;
    while (lock == null && maxIterations-- > 0) {
      Thread.sleep(100);
      lock = output.out.stream()
        .filter(line -> line.startsWith("lock:"))
        .map(line -> line.substring("lock:".length()).trim())
        .map(Path::of)
        .findFirst()
        .orElse(null);
    }
    if (lock == null) {
      fail("tests not started - lock file path not received in time");
    }
    return lock;
  }
}
