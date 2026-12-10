package org.jetbrains.plugins.textmate.editor;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;

@TestApplication
public class TextMateCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testCompletionWithEmptyPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.md_hack", """
      Hello, I love you
      Let me jump in your game
      <caret>""");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).containsOnly("Hello", "I", "love", "you", "Let", "me", "jump", "in", "your", "game");
  }
}
