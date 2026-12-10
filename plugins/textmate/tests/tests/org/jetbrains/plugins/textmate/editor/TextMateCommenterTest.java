package org.jetbrains.plugins.textmate.editor;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Unit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.TEXTMATE_TEST_DATA_PATH;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;

@TestApplication
public class TextMateCommenterTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(TEXTMATE_TEST_DATA_PATH + "/editor/data");
  }

  @Test
  public void testLatexLineCommenter() {
    doLineTest("tex");
  }

  @Test
  public void testPhpLineCommenter() {
    doLineTest("php_hack");
  }

  @Test
  public void testBatLineCommenter() {
    doLineTest("bat_hack");
  }

  @Test
  public void testJsxBlockCommenter() {
    doBlockTest("jsx_hack");
  }

  @Test
  public void testBlockCommenter() {
    doBlockTest("php_hack");
  }

  @Test
  public void testBlockCommenterInInjection() {
    doBlockTest("php_hack");
  }

  @Test
  public void testBlockCommenterInInjection_2() {
    doBlockTest("php_hack");
  }

  @Test
  public void testCommenterInInjectedCode() {
    doBlockTest("php_hack");
  }

  private void doLineTest(String extension) {
    doTest(extension, IdeActions.ACTION_COMMENT_LINE);
  }

  private void doBlockTest(String extension) {
    doTest(extension, IdeActions.ACTION_COMMENT_BLOCK);
  }

  private void doTest(final String extension, final String actionId) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + "." + extension);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.performEditorAction(actionId));
    myFixture.checkResultByFile(testName + "_after." + extension);
  }
}
