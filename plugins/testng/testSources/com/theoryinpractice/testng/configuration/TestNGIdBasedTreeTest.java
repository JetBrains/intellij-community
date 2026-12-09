// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.theoryinpractice.testng.configuration;

import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor;
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter;
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties;
import com.intellij.execution.testframework.sm.runner.SMTestProxy;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.rt.testng.IDEATestNGRemoteListener;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;
import org.testng.ISuite;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;

/** Feeds the output of the TestNG listener to the test tree of a TestNG run configuration. */
@TestApplication
public class TestNGIdBasedTreeTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();

  @Test
  public void testClassThatRunsInTwoPartsShowsEveryMethod(@TestDisposable Disposable disposable) {
    List<String> passed = passedTests(disposable, listener -> {
      // TestNG runs a @BeforeSuite method before the tests of every class, also of a class that comes earlier in the suite.
      Result beforeSuite = new Result("t", "qa.QaSuiteConfigTest", "beforeSuite", null);
      listener.onConfigurationStart(beforeSuite);
      listener.onConfigurationSuccess(beforeSuite);
      for (Result test : List.of(new Result("t", "qa.QaPlainTest", "plainTest", null),
                                 new Result("t", "qa.QaSuiteConfigTest", "suiteConfigTest", null))) {
        listener.onTestStart(test);
        listener.onTestFinished(test);
      }
    });

    assertThat(passed).containsExactlyInAnyOrder("QaSuiteConfigTest.beforeSuite", "QaPlainTest.plainTest",
                                                 "QaSuiteConfigTest.suiteConfigTest");
  }

  @Test
  public void testBlocksThatRunInParallelShowEveryMethod(@TestDisposable Disposable disposable) {
    List<String> passed = passedTests(disposable, listener -> {
      Result a1 = new Result("Block A", "a.ClassA", "test1", null);
      Result a2 = new Result("Block A", "a.ClassA", "test2", null);
      Result b1 = new Result("Block B", "a.ClassB", "test1", null);
      Result b2 = new Result("Block B", "a.ClassB", "test2", null);
      listener.onTestStart(a1);
      listener.onTestStart(b1);
      listener.onTestFinished(a1);
      listener.onTestStart(a2);
      listener.onTestFinished(b1);
      listener.onTestStart(b2);
      listener.onTestFinished(a2);
      listener.onTestFinished(b2);
    });

    assertThat(passed).containsExactlyInAnyOrder("ClassA.test1", "ClassA.test2", "ClassB.test1", "ClassB.test2");
  }

  @Test
  public void testDataProviderRowsOfParallelBlocksShowEveryRow(@TestDisposable Disposable disposable) {
    List<String> passed = passedTests(disposable, listener -> {
      for (int row = 1; row <= 2; row++) {
        for (Result test : List.of(new Result("Block A", "a.ClassA", "dataTest", row),
                                   new Result("Block B", "a.ClassB", "dataTest", row))) {
          listener.onTestStart(test);
          listener.onTestFinished(test);
        }
      }
    });

    assertThat(passed).containsExactlyInAnyOrder("[1]", "[1]", "[2] (1)", "[2] (1)");
  }

  /** The names of the passed tests in the tree, after {@code run} reported its results to the listener. */
  private static List<String> passedTests(Disposable disposable, Consumer<IDEATestNGRemoteListener> run) {
    Project project = projectFixture.get().getProject();
    SMTRunnerConsoleProperties properties =
      new TestNGConfiguration("suite", project).createTestConsoleProperties(DefaultRunExecutor.getRunExecutorInstance());
    Disposer.register(disposable, properties);
    SMTestProxy.SMRootTestProxy root = new SMTestProxy.SMRootTestProxy();
    GeneralIdBasedToSMTRunnerEventsConvertor processor = new GeneralIdBasedToSMTRunnerEventsConvertor(project, root, "TestNG");
    Disposer.register(disposable, processor);
    OutputToGeneralTestEventsConverter converter = new OutputToGeneralTestEventsConverter("TestNG", properties);
    converter.setProcessor(processor);
    processor.onStartTesting();

    ByteArrayOutputStream output = new ByteArrayOutputStream();
    IDEATestNGRemoteListener listener = new IDEATestNGRemoteListener(new PrintStream(output, true, StandardCharsets.UTF_8));
    run.accept(listener);
    listener.onFinish((ISuite)null);
    converter.process(output.toString(StandardCharsets.UTF_8), ProcessOutputTypes.STDOUT);
    converter.flushBufferOnProcessTermination(0);
    processor.onFinishTesting();
    return ContainerUtil.map(ContainerUtil.filter(root.getAllTests(), test -> !test.isSuite() && test.isPassed()), SMTestProxy::getName);
  }

  private record Result(String block, String className, String methodName, Integer row) implements IDEATestNGRemoteListener.ExposedTestResult {
    @Override
    public Object[] getParameters() {
      return row == null ? ArrayUtilRt.EMPTY_OBJECT_ARRAY : new Object[]{row};
    }

    @Override
    public String getMethodName() {
      return methodName;
    }

    @Override
    public String getDisplayMethodName() {
      return methodName;
    }

    @Override
    public String getClassName() {
      return className;
    }

    @Override
    public long getDuration() {
      return 0;
    }

    @Override
    public List<String> getTestHierarchy() {
      return List.of(className, block);
    }

    @Override
    public String getFileName() {
      return null;
    }

    @Override
    public String getXmlTestName() {
      return block;
    }

    @Override
    public Throwable getThrowable() {
      return null;
    }

    @Override
    public List<Integer> getIncludeMethods() {
      return null;
    }

    @Override
    public int getInvocationCount() {
      return 1;
    }
  }
}
