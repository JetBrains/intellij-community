package com.intellij.codeInsight.intention;

import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.ide.DataManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class RemoveEnclosingTagTest {
  private static final String ACTION_ID = "Unwrap";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }

  @Test
  public void test1() { doTest(); }
  @Test
  public void test2() { doTest(); }
  @Test
  public void test3() { doTest(); }
  @Test
  public void test4() {
    doTest("xhtml");
    doTest("html");
    doTest("xml");
  }
  @Test
  public void test5() {
    doTest("xhtml");
    doTest("html");
  }

  private void doTest() {
    doTest("xml");
  }
  private void doTest(String ext) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String path = "/codeInsight/removeTag/";
    String testName = PlatformTestUtil.getTestName(testMethodName, false);
    myFixture.configureByFile(path + testName + "." + ext);
    EdtTestUtil.runInEdtAndWait(RemoveEnclosingTagTest::invokeAction);
    myFixture.checkResultByFile(path + testName + "_after." + ext, true);
  }

  private static void invokeAction() {
    final AnAction action = ActionManager.getInstance().getAction(ACTION_ID);
    //noinspection HardCodedStringLiteral
    assertNotNull(action, "Can find registered action with id=" + ACTION_ID);
    action.actionPerformed(AnActionEvent.createFromAnAction(action, null, "", DataManager.getInstance().getDataContext()));
  }
}
