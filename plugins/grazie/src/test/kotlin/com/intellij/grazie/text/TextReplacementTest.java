package com.intellij.grazie.text;

import com.intellij.grazie.ide.inspection.grammar.quickfix.GrazieReplaceTypoQuickFix;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Pair;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class TextReplacementTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testHonorWordBounds() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.configureByText("a.md", "at on [First model](url)");
    TextContent text = ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, 0, TextContent.TextDomain.ALL));
    List<Pair<SmartPsiFileRange, String>> replacements = ReadAction.computeBlocking(
      () -> GrazieReplaceTypoQuickFix.toFileReplacements(TextRange.from(text.toString().indexOf("on"), "on First".length()), "the first", text)
    );
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () ->
      GrazieReplaceTypoQuickFix.applyReplacements(myFixture.getEditor().getDocument(), replacements));
    myFixture.checkResult("at [the first model](url)"); // the result could be different, but the markup should still be preserved
  }
}
