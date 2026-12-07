// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application.options.codeInsight.editor.quotes;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.EditorTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;

@TestApplication
public class SelectionQuotingTypedHandlerTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

 /**
   * Performs an action as write action
   *
   * @param project Project
   * @param action  Runnable to be executed
   */
  public static void performAction(final Project project, final Runnable action) {
    ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(project, action, "test command", null));
  }

  private static void runTest(@NotNull ThrowableRunnable<Throwable> testRunnable) throws Throwable {
    CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.SURROUND_SELECTION_ON_QUOTE_TYPED = true;
      testRunnable.run();
      return null;
    });
  }

  @Test
  public void testWOSelection() throws Throwable {
    runTest(() -> {
      doTest("\"", "aaa\nbbb\n\n", "\"aaa\nbbb\n\n");
    });
  }

  @Test
  public void testWithSelection() throws Throwable {
    runTest(() -> {
      doTest("\"", "<selection><caret>aaa\n</selection>bbb\n\n", "\"aaa\n\"bbb\n\n");
    });
  }

  @Test
  public void testWithSingleCharSelection() throws Throwable {
    runTest(() -> {
      doTest("\"", "<selection><caret>a</selection>aa\nbbb\n\n", "\"a\"aa\nbbb\n\n");
    });
  }

  @Test
  public void testWithBacktick() throws Throwable {
    runTest(() -> {
      doTest("`", "<selection><caret>a</selection>aa\nbbb\n\n", "`a`aa\nbbb\n\n");
    });
  }

  @Test
  public void testChangeQuotes() throws Throwable {
    runTest(() -> {
      doTest("'", "<selection><caret>\"aaa\"</selection>\nbbb\n\n", "'aaa'\nbbb\n\n");
    });
  }

  @Test
  public void testChangeBrackets() throws Throwable {
    runTest(() -> {
      doTest("[", "<selection><caret>(aaa)</selection>\nbbb\n\n", "[aaa]\nbbb\n\n");
    });
  }

  @Test
  public void testDontChangeBrackets() throws Throwable {
    runTest(() -> {
      doTest("(", "aaa<selection>[foo][bar]<caret></selection>bbb", "aaa([foo][bar])bbb");
    });
  }

  @Test
  public void testDoubleBrackets() throws Throwable {
    runTest(() -> {
      doTest("[", "<selection><caret>[aaa]</selection>\nbbb\n\n", "[[aaa]]\nbbb\n\n");
    });
  }

  @Test
  public void testChangeNonSimilar() throws Throwable {
    runTest(() -> {
      doTest("[", "<selection><caret>\"aaa\"</selection>\nbbb\n\n", "[\"aaa\"]\nbbb\n\n");
    });
  }

  @Test
  public void testReplaceBracketAndText() throws Throwable {
    runTest(() -> {
      doTest("'a", "<selection><caret>\"b\"</selection>\nbbb\n\n", "'a<caret>'\nbbb\n\n");
    });
  }

  @Test
  public void testTripleEnquote() throws Throwable {
    runTest(() -> {
      doTest("\"\"\"", "<selection>text<caret></selection>\nbbb\n\n", "\"\"\"<selection>text</selection>\"\"\"\nbbb\n\n");
    });
  }

  @Test
  public void testMultipleCarets() throws Throwable {
    runTest(() -> {
      doTest("\"",
             "aa<caret>a <selection><caret>bbb</selection> c<selection>c<caret>c</selection>",
             "aa\"<caret>a \"<selection><caret>bbb</selection>\" c\"<selection>cc<caret></selection>\"");
    });
  }

  private void doUpdateQuoteTest(@NotNull String before, @NotNull String expected) {
    String typeChar = before.charAt(0) == '"' ? "'" : "\"";
    StringBuilder selectFirst = new StringBuilder(before).insert(1, "</selection>").insert(0, "<selection><caret>");
    StringBuilder expectedFirst = new StringBuilder(expected).insert(1, "<caret>");
    doTest(typeChar, selectFirst.toString(), expectedFirst.toString());

    StringBuilder selectLast = new StringBuilder(before).insert(before.length() - 1, "<selection><caret>").append("</selection>");
    doTest(typeChar, selectLast.toString(), expected + "<caret>");
  }

  @Test
  public void testUpdatePairQuote() throws Throwable {
    runTest(() -> {
      doUpdateQuoteTest("''", "\"\"");
      doUpdateQuoteTest("'aa'", "\"aa\"");
    });
  }

  @Test
  public void testUpdatePairQuoteFixEscaping() throws Throwable {
    runTest(() -> {
      doUpdateQuoteTest("'aa\\'bb'", "\"aa'bb\"");
      doUpdateQuoteTest("'AA\\'\\'BB\\\\\\'CC\\nDD\"\"EE\\\"FF'", "\"AA''BB\\\\'CC\\nDD\\\"\\\"EE\\\"FF\"");
      doUpdateQuoteTest("\"AA\\\"BB'CC\\'DD\"", "'AA\"BB\\'CC\\'DD'");
    });
  }

  @Test
  public void testMathExpression() throws Throwable {
    runTest(() -> {
      doTest("<",
             "a <selection><caret>></selection>= b",
             "a <<caret>= b");
    });
  }

  @Test
  public void testMathExpression2() throws Throwable {
    runTest(() -> {
      doTest("<",
             "a <selection><caret>>=</selection> b",
             "a <<caret> b");
    });
  }
  private void doTest(@NotNull final String cs, @NotNull String before, @NotNull String expected) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, before);
    EditorActionManager.getInstance();
    final TypedAction typedAction = TypedAction.getInstance();

    runInEdtAndWait(() -> {
      for (int i = 0, max = cs.length(); i < max; i++) {
        type(typedAction, cs.charAt(i));
      }
    });
    myFixture.checkResult(expected);
  }

  private void type(@NotNull TypedAction typedAction, char c) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Runnable typing = () -> typedAction.actionPerformed(myFixture.getEditor(), c, ((EditorEx)myFixture.getEditor()).getDataContext());
    EditorTestFixture.runLetterTyping(c, myFixture.getEditor(), myFixture.getProject(), typing,
                                      () -> performAction(myFixture.getProject(), typing));
  }

  @Test
  public void testRuby7852ErrantEditor() throws Throwable {
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText(FileTypes.PLAIN_TEXT, "\"aaa\"\nbbb\n\n");
      runInEdtAndWait(() -> {
        myFixture.getEditor().getCaretModel().moveToOffset(0);
        myFixture.getEditor().getSelectionModel().setSelection(0, 5);
        EditorActionManager.getInstance();
        final TypedAction typedAction = TypedAction.getInstance();
        performAction(myFixture.getProject(),
                      () -> typedAction.actionPerformed(myFixture.getEditor(), '\'', ((EditorEx)myFixture.getEditor()).getDataContext()));
        myFixture.getEditor().getSelectionModel().removeSelection();
        myFixture.checkResult("'aaa'\nbbb\n\n");

        myFixture.getEditor().getCaretModel().moveToOffset(myFixture.getEditor().getDocument().getLineStartOffset(3));
        type(typedAction, 'A');
        type(typedAction, 'B');
        myFixture.checkResult("'aaa'\nbbb\n\nAB");
      });
    });
  }
}