// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit4;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor;
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter;
import com.intellij.execution.testframework.sm.runner.SMTestProxy;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiClass;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@ParameterizedClass(name = "{0}, {1}", quoteTextArguments = false)
@MethodSource("data")
public class SpockIntegrationTest {
  public static Collection<Object[]> data() {
    return Arrays.asList(new Object[]{"2.0-groovy-3.0", "org.codehaus.groovy:groovy:3.0.25"},
                         new Object[]{"2.3-groovy-3.0", "org.codehaus.groovy:groovy:3.0.25"},
                         new Object[]{"2.3-groovy-4.0", "org.apache.groovy:groovy:4.0.28"}
    );
  }

  @Parameter(0)
  public String spockVersion;

  @Parameter(1)
  public String groovyCoordinate;

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        _ -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/spock"))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  private void setupModule(ConfigurationTestFixture f) throws Exception {
    f.setUpDefaultModule();
    ArtifactRepositoryManager repoManager = getRepoManager();
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor(groovyCoordinate), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.spockframework:spock-core:" + spockVersion), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.4.0"), repoManager);
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("org.junit.platform", "junit-platform-engine", "1.4.0"), repoManager);
  }

  @Test
  public void testRunClass() throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "TestSpec");
    assertNotNull(psiClass);
    JUnitConfiguration configuration = myFixture.createConfiguration(psiClass);
    ProcessOutput processOutput = doStartTestsProcess(configuration);

    assertTrue(processOutput.out.toString().contains("Test1"));

    String actual = getNormalizedOutput(processOutput);
    assertEquals("""
                   ##TC[enteredTheMatrix]
                   ##TC[suiteTreeNode id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='simple' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/simple' metainfo='']
                   ##TC[suiteTreeNode id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/passing single test' metainfo='']
                   ##TC[suiteTreeNode id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/failing single test' metainfo='']
                   ##TC[suiteTreeStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/passing multiple-where test' metainfo='java.lang.Object']
                   ##TC[suiteTreeEnded id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[suiteTreeStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/failing multiple-where test' metainfo='java.lang.Object']
                   ##TC[suiteTreeEnded id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[suiteTreeStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='mixed multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/mixed multiple-where test' metainfo='java.lang.Object']
                   ##TC[suiteTreeEnded id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='mixed multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[treeEnded]
                   ##TC[rootName name='TestSpec' location='java:suite://TestSpec']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='simple' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/simple' metainfo='']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='simple' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/passing single test' metainfo='']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/failing single test' metainfo='']
                   ##TC[testFailed id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' message='Condition not satisfied:|n|nfalse|n' details='TRACE']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing single test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[testSuiteStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/passing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='passing multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/passing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='passing multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='passing multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/passing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='passing multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testSuiteFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='passing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[testSuiteStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/failing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='failing multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/failing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFailed id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='failing multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' message='Condition not satisfied:|n|nsomething == (something + 1)|n||         ||   ||         |||n0         ||   0         1|n          false|n' expected='1|n' actual='0|n' details='TRACE']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='failing multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='failing multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/failing multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFailed id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='failing multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' message='Condition not satisfied:|n|nsomething == (something + 1)|n||         ||   ||         |||n1         ||   1         2|n          false|n' expected='2|n' actual='1|n' details='TRACE']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='failing multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testSuiteFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='failing multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   ##TC[testSuiteStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='mixed multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0' locationHint='java:test://TestSpec/mixed multiple-where test' metainfo='java.lang.Object']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='mixed multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/mixed multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' name='mixed multiple-where test |[something: 0, #0|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:0|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testStarted id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='mixed multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' locationHint='java:test://TestSpec/mixed multiple-where test' metainfo='java.lang.Object']
                   ##TC[testFailed id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='mixed multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' message='Condition not satisfied:|n|nsomething == 0|n||         |||n1         false|n' expected='0|n' actual='1|n' details='TRACE']
                   ##TC[testFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' name='mixed multiple-where test |[something: 1, #1|]' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]/|[iteration:1|]' parentNodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]']
                   ##TC[testSuiteFinished id='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' name='mixed multiple-where test' nodeId='|[engine:spock|]/|[spec:TestSpec|]/|[feature:$spock_feature|]' parentNodeId='0']
                   """, actual);
  }

  @Test
  public void testFailingIterationFailsFeature() throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule(), "TestSpec");
    assertNotNull(psiClass);
    ProcessOutput processOutput = doStartTestsProcess(myFixture.createConfiguration(psiClass));

    SMTestProxy.SMRootTestProxy root = new SMTestProxy.SMRootTestProxy();
    GeneralIdBasedToSMTRunnerEventsConvertor processor = new GeneralIdBasedToSMTRunnerEventsConvertor(myFixture.getProject(), root, "JUnit");
    OutputToGeneralTestEventsConverter converter = new OutputToGeneralTestEventsConverter("JUnit", false, false, false);
    try {
      converter.setProcessor(processor);
      processor.onStartTesting();
      for (ServiceMessage message : processOutput.messages) {
        converter.process(message.asString() + "\n", ProcessOutputTypes.STDOUT);
      }
      processor.onFinishTesting();
    }
    finally {
      Disposer.dispose(converter);
      Disposer.dispose(processor);
    }

    String actual = printTree(root);
    assertEquals("""
                   [root]: FAILED_INDEX
                     simple: PASSED_INDEX
                     passing single test: PASSED_INDEX
                     failing single test: FAILED_INDEX
                     passing multiple-where test: PASSED_INDEX
                       passing multiple-where test [something: 0, #0]: PASSED_INDEX
                       passing multiple-where test [something: 1, #1]: PASSED_INDEX
                     failing multiple-where test: FAILED_INDEX
                       failing multiple-where test [something: 0, #0]: FAILED_INDEX
                       failing multiple-where test [something: 1, #1]: FAILED_INDEX
                     mixed multiple-where test: FAILED_INDEX
                       mixed multiple-where test [something: 0, #0]: PASSED_INDEX
                       mixed multiple-where test [something: 1, #1]: FAILED_INDEX
                   """, actual);
  }

  private static String printTree(SMTestProxy root) {
    StringBuilder builder = new StringBuilder();
    printTree(root, "", builder);
    return builder.toString();
  }

  private static void printTree(SMTestProxy proxy, String indent, StringBuilder builder) {
    builder.append(indent).append(proxy.getName()).append(": ").append(proxy.getMagnitudeInfo()).append('\n');
    for (SMTestProxy child : proxy.getChildren()) {
      printTree(child, indent + "  ", builder);
    }
  }

  private static String getNormalizedOutput(ProcessOutput processOutput) {
    String out = processOutput.messages.stream()
      .map(ServiceMessage::asString)
      .collect(Collectors.joining("\n"));
    return out
             .replace("##teamcity[", "##TC[")
             .replaceAll(" duration='[0-9]+'", "")
             .replaceAll(" durationStrategy='[^']*'", "")
             .replaceAll("details='.*?']", "details='TRACE']")
             .replaceAll("\\$spock_feature(_[0-9]+)+", "\\$spock_feature") + "\n";
  }
}
