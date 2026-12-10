package org.jetbrains.plugins.textmate.editor;

import com.intellij.codeInsight.CodeInsightSettings;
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
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;

@TestApplication
public class TextMateTypedHandlerTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
  }

  @Test
  public void testQuotes_1() {
    doTest("<caret>", "md_hack", "\"", "\"<caret>\"");
  }

  @Test
  public void testQuotes_2() {
    doTest("\"<caret>\"", "md_hack", "\"", "\"\"<caret>");
  }

  @Test
  public void testQuotesAfterSpecSymbol_1() {
    doTest("\"asd<caret>", "md_hack", "\"", "\"asd\"<caret>");
  }

  @Test
  public void testQuotesAfterSpecSymbol_2() {
    doTest("\"asd <caret>", "md_hack", "\"", "\"asd \"<caret>\"");
  }

  @Test
  public void testQuotesAfterSpecSymbol_3() {
    doTest("\"asd(<caret>", "md_hack", "\"", "\"asd(\"<caret>\"");
  }

  @Test
  public void testQuotesBeforeChar() {
    doTest("\"asd <caret>asd", "md_hack", "\"", "\"asd \"<caret>asd");
  }

  @Test
  public void testTagsInHtml() {
    doTest("<html><caret></html>", "md_hack", "<", "<html><<caret>></html>");
  }

  @Test
  public void testTagsInJsx() {
    doTest("var a = <div><caret></div>", "jsx_hack", "<", "var a = <div><<caret>></div>");
  }

  @Test
  public void testBracePairInLatex_1() {
    doTest("<caret>", "tex", "`", "`<caret>'");
  }

  @Test
  public void testBracePairInLatex_2() {
    doTest("`<caret>'", "tex", "'", "`'<caret>");
  }

  @Test
  public void testMultiCharBraces() {
    doTest("/*<caret>", "js_hack", "*", "/**<caret> */");
  }

  @Test
  public void testDisabledSmartBraces() {
    doTest("\\<caret>", "text", "`", "\\`<caret>");
  }

  @Test
  public void testDisableQuotes() {
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean oldValue = settings.AUTOINSERT_PAIR_QUOTE;
    try {
      settings.AUTOINSERT_PAIR_QUOTE = false;
      doTest("<caret>", "md_hack", "\"", "\"<caret>");
    }
    finally {
      settings.AUTOINSERT_PAIR_QUOTE = oldValue;
    }
  }

  @Test
  public void testDisableBraces() {
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean oldValue = settings.AUTOINSERT_PAIR_BRACKET;
    try {
      settings.AUTOINSERT_PAIR_BRACKET = false;
      doTest("<html><caret></html>", "md_hack", "<", "<html><<caret></html>");
    }
    finally {
      settings.AUTOINSERT_PAIR_BRACKET = oldValue;
    }
  }

  private void doTest(String source, String extension, String toType, String expected) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(PlatformTestUtil.getTestName(testMethodName, true) + "." + extension, source);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.type(toType));
    myFixture.checkResult(expected);
  }
}
