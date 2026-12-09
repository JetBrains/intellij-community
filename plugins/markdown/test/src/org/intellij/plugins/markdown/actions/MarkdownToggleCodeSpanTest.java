package org.intellij.plugins.markdown.actions;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.markdown.editor.MarkdownEditorTestUtil;
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes;
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/plugins/markdown/test/data/actions/toggleCodeSpan")
public class MarkdownToggleCodeSpanTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testSimple() {
    doTest();
  }

  @Test
  public void testWholeLine() {
    doTest();
  }

  @Test
  public void testLineWithTrailingNewline() {
    doTest();
  }

  @Test
  public void testMultipleLinesWithBackticks() {
    doTest();
  }

  @Test
  public void testPartialLines() {
    doTest();
  }

  @Test
  public void testBlockQuoteLines() {
    doTest();
  }

  @Test
  public void testBlockQuotePartialLines() {
    doTest();
  }

  @Test
  public void testListItemLines() {
    doTest();
  }

  @Test
  public void testListItemFirstLine() {
    doTest();
  }

  @Test
  public void testSeparateBlockQuotes() {
    doTest();
  }

  @Test
  public void testIndentedLines() {
    doTest();
  }

  @Test
  public void testBlockQuoteLineWithoutSpace() {
    doTest();
  }

  @Test
  public void testTrailingBlankLine() {
    doTest();
  }

  @Test
  public void testLazyListLine() {
    doTest();
  }

  @Test
  public void testListItemWithTab() {
    doTest();
  }

  @Test
  public void testSelectionFromLineEnd() {
    doTest();
  }

  @Test
  public void testBlankLineAfterPartialLine() {
    doTest();
  }

  @Test
  public void testListItemInBlockQuote() {
    doTest();
  }

  @Test
  public void testMultipleListItems() {
    doTest();
  }

  @Test
  public void testHeadingText() {
    doTest();
  }

  @Test
  public void testEmptyListItem() {
    doTest();
  }

  @Test
  public void testSurroundCodeWithBackticks() {
    doTest();
  }

  @Test
  public void testSurroundCodeWithBackticksCancel() {
    doTest();
  }

  @Test
  public void testDisabledInsideFencedCodeBlock() {
    doTest(false);
  }

  @Test
  public void testTableRowSelectionDoesNotIncludePadding() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("some.md", """
      | Feature | Markdown | MDX |
      |---------|----------|-----|
      | <caret>Headings | yes | yes |
      | React | no | yes |
      """.trim());
    EdtTestUtil.runInEdtAndWait(() -> {
      MarkdownEditorTestUtil.executeAction(myFixture, "Markdown.Table.SelectRow");
      MarkdownEditorTestUtil.executeAction(myFixture, MarkdownStylingActionIds.TOGGLE_CODE_SPAN);
      myFixture.checkResult("""
        | Feature | Markdown | MDX |
        |---------|----------|-----|
        | `Headings` | `yes` | `yes` |
        | React | no | yes |
        """.trim());
    });
  }

  @Test
  public void testDisabledWhenSelectionEndsOnClosingBacktick() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("some.md", "See `one-<selection>two`</selection> here");
    EdtTestUtil.runInEdtAndWait(() -> {
      AnAction action = ActionManager.getInstance().getAction(MarkdownStylingActionIds.TOGGLE_CODE_SPAN);
      assertFalse(EditorTestUtil.checkActionIsEnabled(myFixture.getEditor(), action));
    });
  }

  @Test
  public void testSelectionOfContentAndClosingBacktickRemovesCodeSpan() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("some.md", "See `<selection>one-two`</selection> here");
    EdtTestUtil.runInEdtAndWait(() -> {
      MarkdownEditorTestUtil.executeAction(myFixture, MarkdownStylingActionIds.TOGGLE_CODE_SPAN);
      myFixture.checkResult("See <selection>one-two</selection> here");
    });
  }

  private void doTest() {
    doTest(true);
  }

  private void doTest(boolean actionIsEnabled) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName + "_before.md");
    EdtTestUtil.runInEdtAndWait(() -> {
      AnAction action = ActionManager.getInstance().getAction(MarkdownStylingActionIds.TOGGLE_CODE_SPAN);
      assertEquals(actionIsEnabled, EditorTestUtil.checkActionIsEnabled(myFixture.getEditor(), action));
      if (actionIsEnabled) {
        MarkdownEditorTestUtil.executeAction(myFixture, MarkdownStylingActionIds.TOGGLE_CODE_SPAN);
      }
      myFixture.checkResultByFile(testName + "_after.md");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
      for (var fence : PsiTreeUtil.findChildrenOfType(myFixture.getFile(), MarkdownCodeFence.class)) {
        assertNotNull(fence.getNode().findChildByType(MarkdownTokenTypes.CODE_FENCE_END), "Unclosed code fence: " + fence.getText());
      }
    });
  }
}
