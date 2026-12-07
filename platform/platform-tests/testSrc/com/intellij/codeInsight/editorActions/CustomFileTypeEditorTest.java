// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.editorActions;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.ide.highlighter.HighlighterFactory;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.impl.AbstractFileType;
import com.intellij.psi.CustomHighlighterTokenType;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.EditorTestUtil.BACKSPACE_FAKE_CHAR;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * @author Maxim.Mossienko
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/platform/platform-tests/testData/editor/actionsInCustomFileType")
public class CustomFileTypeEditorTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private void _testBlockNavigation(String test, String ext) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(test + "." + ext);
    runInEdtAndWait(() -> performEndBlockAction());
    myFixture.checkResultByFile(test + "_after." + ext);

    myFixture.configureByFile(test + "_after." + ext);
    runInEdtAndWait(() -> performStartBlockAction());
    myFixture.checkResultByFile(test + "." + ext);
  }

  private void performStartBlockAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EditorActionHandler actionHandler = new CodeBlockStartAction().getHandler();
    actionHandler.execute(myFixture.getEditor(), myFixture.getEditor().getCaretModel().getPrimaryCaret(),
                          ((EditorEx)myFixture.getEditor()).getDataContext());
  }

  private void performEndBlockAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EditorActionHandler actionHandler = new CodeBlockEndAction().getHandler();
    actionHandler.execute(myFixture.getEditor(), myFixture.getEditor().getCaretModel().getPrimaryCaret(),
                          ((EditorEx)myFixture.getEditor()).getDataContext());
  }

  @Test
  public void testBlockNavigation() {
    _testBlockNavigation("blockNavigation","cs");
  }

  @Test
  public void testInsertDeleteQuotes() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("InsertDeleteQuote.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '"'));
    myFixture.checkResultByFile("InsertDeleteQuote_after.cs");

    myFixture.configureByFile("InsertDeleteQuote_after.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), BACKSPACE_FAKE_CHAR));
    myFixture.checkResultByFile("InsertDeleteQuote.cs");

    FileType extension = FileTypeManager.getInstance().getFileTypeByExtension("pl");
    assertInstanceOf(AbstractFileType.class, extension, "Test is not set up correctly:" + extension);
    myFixture.configureByFile("InsertDeleteQuote.pl");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '"'));
    myFixture.checkResultByFile("InsertDeleteQuote_after.pl");

    myFixture.configureByFile("InsertDeleteQuote_after.pl");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), BACKSPACE_FAKE_CHAR));
    myFixture.checkResultByFile("InsertDeleteQuote.pl");

    myFixture.configureByFile("InsertDeleteQuote.aj");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '"'));
    myFixture.checkResultByFile("InsertDeleteQuote_after.aj");

    myFixture.configureByFile("InsertDeleteQuote_after.aj");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), BACKSPACE_FAKE_CHAR));
    myFixture.checkResultByFile("InsertDeleteQuote.aj");
  }

  @Test
  public void testInsertDeleteBracket() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("InsertDeleteBracket.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '['));
    myFixture.checkResultByFile("InsertDeleteBracket_after.cs");

    myFixture.configureByFile("InsertDeleteBracket_after.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), BACKSPACE_FAKE_CHAR));
    myFixture.checkResultByFile("InsertDeleteBracket.cs");

    myFixture.configureByFile("InsertDeleteBracket_after.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), ']'));
    myFixture.checkResultByFile("InsertDeleteBracket_after2.cs");
  }

  @Test
  public void testInsertDeleteParenth() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("InsertDeleteParenth.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '('));
    myFixture.checkResultByFile("InsertDeleteParenth_after.cs");

    myFixture.configureByFile("InsertDeleteParenth_after.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), BACKSPACE_FAKE_CHAR));
    myFixture.checkResultByFile("InsertDeleteParenth.cs");

    myFixture.configureByFile("InsertDeleteParenth_after.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), ')'));
    myFixture.checkResultByFile("InsertDeleteParenth_after2.cs");

    myFixture.configureByFile("InsertDeleteParenth2_2.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '('));
    myFixture.checkResultByFile("InsertDeleteParenth2_2_after.cs");

    myFixture.configureByFile("InsertDeleteParenth2.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '('));
    myFixture.checkResultByFile("InsertDeleteParenth2_after.cs");
  }

  private void checkTyping(String fileName, String before, char typed, String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(fileName, before);
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), typed));
    myFixture.checkResult(after);
  }

  @Test
  public void testParenthesesBeforeNonWs() {
    checkTyping("a.cs", "<caret>a", '(', "(<caret>a");
    checkTyping("a.cs", "<caret>@a", '(', "(<caret>@a");
    checkTyping("a.cs", "<caret>(a", '(', "(<caret>(a");
    checkTyping("a.cs", "<caret>[a", '(', "(<caret>[a");
    checkTyping("a.cs", "<caret> (a", '(', "(<caret>) (a");
    checkTyping("a.cs", "(<caret>)", '(', "((<caret>))");
    checkTyping("a.cs", "(<caret>,)", '(', "((<caret>),)");

    checkTyping("a.cs", "<caret>a",   '[', "[<caret>a");
    checkTyping("a.cs", "<caret>@a",  '[', "[<caret>@a");
    checkTyping("a.cs", "<caret>(a",  '[', "[<caret>(a");
    checkTyping("a.cs", "<caret>[a",  '[', "[<caret>[a");
    checkTyping("a.cs", "<caret> (a", '[', "[<caret>] (a");
  }

  @Test
  public void testQuoteBeforeNonWs() {
    checkTyping("a.cs", "<caret>a", '"', "\"<caret>a");
    checkTyping("a.cs", "<caret> ", '"', "\"<caret>\" ");

    checkTyping("a.cs", "<caret>a", '\'', "'<caret>a");
    checkTyping("a.cs", "<caret> ", '\'', "'<caret>' ");
  }

  @Test
  public void testReplaceQuoteDontSurroundSelection() {
    CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.SURROUND_SELECTION_ON_QUOTE_TYPED = false;
      settings.AUTOINSERT_PAIR_QUOTE = false;
      checkTyping("a.cs", "<caret><selection>\"</selection>a\"", '\'', "'<caret>a\"");
      checkTyping("a.cs", "<caret><selection>\"</selection>a'", '\'', "'<caret>a'");
      checkTyping("a.cs", "\"a<caret><selection>\"</selection>", '\'', "\"a'<caret>");
      checkTyping("a.cs", "'a<caret><selection>\"</selection>", '\'', "'a'<caret>");

      checkTyping("a.cs", "<caret><selection>'</selection>a\"", '\"', "\"<caret>a\"");
      checkTyping("a.cs", "<caret><selection>'</selection>a'", '\"', "\"<caret>a'");
      checkTyping("a.cs", "\"a<caret><selection>'</selection>", '\"', "\"a\"<caret>");
      checkTyping("a.cs", "'a<caret><selection>'</selection>", '\"', "'a\"<caret>");
      return null;
    });
  }

  @Test
  public void testReplaceQuoteDontInsertPair() {
    CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.AUTOINSERT_PAIR_QUOTE = false;
      checkTyping("a.cs", "<caret><selection>\"</selection>a\"", '\'', "'<selection><caret>\"</selection>'a\"");
      checkTyping("a.cs", "<caret><selection>\"</selection>a'", '\'', "'<selection><caret>\"</selection>'a'");
      checkTyping("a.cs", "\"a<caret><selection>\"</selection>", '\'', "\"a'<selection><caret>\"</selection>'");
      checkTyping("a.cs", "'a<caret><selection>\"</selection>", '\'', "'a'<selection><caret>\"</selection>'");
      checkTyping("a.cs", "<caret><selection>'</selection>a\"", '\"', "\"<selection><caret>'</selection>\"a\"");
      checkTyping("a.cs", "<caret><selection>'</selection>a'", '\"', "\"<selection><caret>'</selection>\"a'");
      checkTyping("a.cs", "\"a<caret><selection>'</selection>", '\"', "\"a\"<selection><caret>'</selection>\"");
      checkTyping("a.cs", "'a<caret><selection>'</selection>", '\"', "'a\"<selection><caret>'</selection>\"");
      return null;
    });
  }

  @Test
  public void testReplaceQuote() {
    checkTyping("a.cs", "<caret><selection>\"</selection>a\"", '\'', "'<caret>a'");
    checkTyping("a.cs", "<caret><selection>\"</selection>a'", '\'', "'<selection><caret>\"</selection>'a'");
    checkTyping("a.cs", "\"a<caret><selection>\"</selection>", '\'', "'a'<caret>");
    checkTyping("a.cs", "'a<caret><selection>\"</selection>", '\'', "'a'<selection><caret>\"</selection>'");
    checkTyping("a.cs", "<caret><selection>'</selection>a\"", '\"', "\"<selection><caret>'</selection>\"a\"");
    checkTyping("a.cs", "<caret><selection>'</selection>a'", '\"', "\"<caret>a\"");
    checkTyping("a.cs", "\"a<caret><selection>'</selection>", '\"', "\"a\"<selection><caret>'</selection>\"");
    checkTyping("a.cs", "'a<caret><selection>'</selection>", '\"', "\"a\"<caret>");
  }

  @Test
  public void testNoPairedBracesInPlainText() {
    checkTyping("a.txt", "<caret>", '(', "(<caret>");
    checkTyping("a.txt", "{<caret>}", '}', "{}<caret>}");
  }

  @Test
  public void testClosingBraceInPlainText() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", "<caret>");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '('));
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), ')'));
    myFixture.checkResult("()<caret>");
  }

  @Test
  public void testInsertBraceOnEnter() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("InsertBraceOnEnter.cs");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '\n'));
    myFixture.checkResultByFile("InsertBraceOnEnter_after.cs");
  }

  @Test
  public void testInsertBraceOnEnterJavaFx() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = "InsertBraceOnEnterJavaFx";
    myFixture.configureByFile(testName + ".fx");
    runInEdtAndWait(() -> EditorTestUtil.performTypingAction(myFixture.getEditor(), '\n'));
    myFixture.checkResultByFile(testName + "_after.fx");
  }

  @Test
  public void testHaskel() {
    EditorHighlighter highlighter = HighlighterFactory.createHighlighter(projectFixture.get(), "A.hs");
    //                   0123456789012345678 9 0123 45 6 7
    highlighter.setText("{-# #-} module");
    HighlighterIterator iterator = highlighter.createIterator(2);
    assertEquals(CustomHighlighterTokenType.MULTI_LINE_COMMENT, iterator.getTokenType());

    iterator = highlighter.createIterator(12);
    assertEquals(CustomHighlighterTokenType.KEYWORD_1, iterator.getTokenType());
  }
}
