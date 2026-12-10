package org.jetbrains.plugins.textmate.spellchecker;

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;

@TestApplication
public class TextMateSpellcheckingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testSimple() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(GrazieSpellCheckingInspection.class);
    myFixture.configureByText("test.md_hack", "some <TYPO>typooo</TYPO>");
    myFixture.checkHighlighting();
  }
}
