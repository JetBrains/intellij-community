package org.jetbrains.plugins.textmate.editor;

import com.intellij.codeInsight.highlighting.BraceMatchingUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class TextMateBraceMatcherTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testBracesInLatex() {
    codeInsightFixture.get().configureByText("text.tex", "\\setlength<caret>{\\parskip}");
    assertEquals(19, getMatchedOffset());
  }

  @Test
  public void testMultiCharBracesInJs() {
    codeInsightFixture.get().configureByText("text.js_hack", "<caret>/** hello */");
    assertEquals(10, getMatchedOffset());
  }

  @Test
  public void testMatchingInInjectedCode() {
    codeInsightFixture.get().configureByText("text.md_hack", "<html><caret><p>Paragraph</p></html>");
    assertEquals(8, getMatchedOffset());
  }

  @Test
  public void testJsx() {
    codeInsightFixture.get().configureByText("text.jsx_hack", "foo() {<caret> return <p>Paragraph</p>;}");
    assertEquals(32, getMatchedOffset());
  }

  @Test
  public void testJsxTags() {
    codeInsightFixture.get().configureByText("text.jsx_hack", "foo() { return <caret><p>Paragraph</p>;}");
    assertEquals(17, getMatchedOffset());
  }

  @Test
  public void testBrackets() {
    codeInsightFixture.get().configureByText("text.md_hack", "<caret>[link](url)");
    assertEquals(5, getMatchedOffset());
  }

  private int getMatchedOffset() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return ReadAction
      .compute(() -> BraceMatchingUtil.getMatchedBraceOffset(myFixture.getEditor(), true, myFixture.getFile()));
  }
}
