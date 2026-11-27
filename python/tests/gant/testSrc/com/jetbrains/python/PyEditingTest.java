// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.idea.TestFor;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyEditingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testNoPairedParenthesesBeforeIdentifier() {       // PY-290
    assertEquals("(abc", doTestTyping("abc", 0, '('));
  }

  @Test
  public void testPairedParenthesesAtEOF() {
    assertEquals("abc()", doTestTyping("abc", 3, '('));
  }

  @Test
  public void testPairedQuotesInRawString() {   // PY-263
    assertEquals("r''", doTestTyping("r", 1, '\''));
  }

  @Test
  public void testQuotesInString() {   // PY-5041
    assertEquals("'st''ring'", doTestTyping("'st'ring'", 3, '\''));
  }

  @Test
  public void testNonClosingQuoteAtIdent() {   // PY-380
    assertEquals("'abc", doTestTyping("abc", 0, '\''));
  }

  @Test
  public void testNonClosingQuoteAtNumber() {   // PY-380
    assertEquals("'123", doTestTyping("123", 0, '\''));
  }

  @Test
  public void testAutoClosingQuoteAtRBracket() {
    assertEquals("'']", doTestTyping("]", 0, '\''));
  }

  @Test
  public void testAutoClosingQuoteAtRParen() {
    assertEquals("'')", doTestTyping(")", 0, '\''));
  }

  @Test
  public void testAutoClosingQuoteAtComma() {
    assertEquals("'',", doTestTyping(",", 0, '\''));
  }

  @Test
  public void testAutoClosingQuoteAtSpace() {
    assertEquals("'' ", doTestTyping(" ", 0, '\''));
  }

  // PY-1779
  @Test
  public void testAutoCloseTriple() {
    assertEquals("''''''", doTestTyping("''", 2, '\''));
  }

  // PY-1779
  @Test
  public void testAutoRemoveTriple() {
    doTestBackspace("closedTripleQuoteBackspace", new LogicalPosition(1, 3));
  }

  // PY-19084
  @Test
  public void testNoAoutoclosingAtTheEnd() {
    assertEquals("'''docstring'''", doTestTyping("'''docstring''", 14,  '\''));
  }

  @Test
  public void testAutoCloseAfterIllegalPrefix() {
    assertEquals("rrr''", doTestTyping("rrr", 3, '\''));
  }

  // PY-18972
  @Test
  public void testFStringAutomaticallyInsertedClosingQuotes() {
    assertEquals("f''", doTestTyping("f", 1, '\''));
    assertEquals("rf''", doTestTyping("rf", 2, '\''));
    assertEquals("fr''", doTestTyping("fr", 2, '\''));
    assertEquals("fr''''''", doTestTyping("fr''", 4, "'"));
    assertEquals("fr''''''", doTestTyping("fr''", 3, "''"));
  }

  // PY-32872
  @Test
  public void testClosingQuotesCompletionForTripleQuotedFString() {
    assertEquals("f''''''\n", doTestTyping("f''\n", 3, "'"));
  }

  // PY-33901
  @Test
  public void testFStringManuallyInsertedClosingQuotes() {
    assertEquals("f'foo'", doTestTyping("f'foo", 5, "'"));
    assertEquals("f'''foo'''", doTestTyping("f'''foo''", 9, "'"));
  }

  // PY-35434
  @Test
  public void testFStringQuoteInTextPartNotDuplicated() {
    assertEquals("f'\"]'", doTestTyping("f']'", 2, '"'));
    assertEquals("f'\" '", doTestTyping("f' '", 2, '"'));
    assertEquals("f'''foo\" '''", doTestTyping("f'''foo '''", 7, '"'));
    assertEquals("f'''foo\"\n'''", doTestTyping("f'''foo\n'''", 7, '"'));
  }

  // PY-35461
  @Test
  public void testFStringAutomaticClosingQuotesRemoval() {
    doTestBackspace("f'<caret>'", "f");
    doTestBackspace("f'''<caret>'''", "f");
  }

  @Test
  public void testNoClosingQuotesAfterTripleQuotesInsideTripleQuotedFString() {
    assertEquals("f'''\"\"\"@'''", doTestTyping("f'''\"\"@'''", 6, "\""));
  }

  @Test
  public void testFStringFragmentBraces() {
    assertEquals("f'{}'", doTestTyping("f''", 2, '{'));
  }

  @Test
  public void testEnterInMultilineFStringFragment() {
    doTestEnter("f'''{1 +<caret> 2}'''",
                "f'''{1 +\n" +
                "     2}'''");
  }

  @Test
  public void testEnterInSingleLineFStringFragment() {
    doTestEnter("f'foo{1 +<caret> 2}bar'",
                "f'foo{1 +\n" +
                "      2}bar'");
  }

  @Test
  public void testEnterInFStringTextPart() {
    doTestEnter("f'foo<caret>bar'", "f'foo' \\\n" +
                                    "f'bar'");
  }

  // PY-31984
  @Test
  public void testEnterInFStringRightBeforeFragment() {
    doTestEnter("f'foo<caret>{42}bar'", "f'foo' \\\n" +
                                        "f'{42}bar'");
  }

  // PY-32918
  @Test
  public void testEnterInFStringRightBeforeClosingQuote() {
    doTestEnter("(f'foo{42}bar<caret>')", "(f'foo{42}bar'\n" +
                                          " f'')");
  }

  // PY-32873
  @Test
  public void testEnterInTripleQuotedFStringRightBeforeClosingQuotes() {
    doTestEnter("f\"\"\"<caret>\"\"\"", "f\"\"\"\n" +
                                        "<caret>\"\"\"");
  }

  // PY-32864
  @Test
  public void testIndentationOfTripleQuotedFStringContent() {
    doTestEnter("""
                  if True:
                      s = f""\"
                          SELECT<caret>
                  ""\"""",
                """
                  if True:
                      s = f""\"
                          SELECT
                          <caret>
                  ""\""""
                );
  }

  @Test
  public void testOvertypeFromInside() {
    assertEquals("''", doTestTyping("''", 1, '\''));
  }

  @Test
  public void testGreedyBackspace() {  // PY-254
    final EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    boolean oldVSpaceValue = settings.isVirtualSpace();
    try {
      settings.setVirtualSpace(true);
      doTestBackspace("py254", new LogicalPosition(4, 8));
    }
    finally {
      settings.setVirtualSpace(oldVSpaceValue);
    }
  }

  @Test
  public void testUnindentBackspace() {  // PY-853
    doTestBackspace("smartUnindent", new LogicalPosition(1, 4));
  }

  @Test
  public void testUnindentTab() {  // PY-1270
    doTestBackspace("unindentTab", new LogicalPosition(4, 4));
  }

  private void doTestBackspace(final String fileName, final LogicalPosition pos) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("/editing/" + fileName + ".before.py");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getEditor().getCaretModel().moveToLogicalPosition(pos);
      py.get().pressButton(IdeActions.ACTION_EDITOR_BACKSPACE);
    });
    myFixture.checkResultByFile("/editing/" + fileName + ".after.py", true);
  }

  private void doTestBackspace(final String before, final String after) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, before);
    EdtTestUtil.runInEdtAndWait(() -> py.get().pressButton(IdeActions.ACTION_EDITOR_BACKSPACE));
    myFixture.checkResult(after);
  }

  @Test
  public void testUncommentWithSpace() {   // PY-980
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("/editing/uncommentWithSpace.before.py");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getEditor().getCaretModel().moveToLogicalPosition(new LogicalPosition(0, 1));
      PlatformTestUtil.invokeNamedAction(IdeActions.ACTION_COMMENT_LINE);
    });
    myFixture.checkResultByFile("/editing/uncommentWithSpace.after.py", true);
  }

  @Test
  public void testEnterInLineComment() {  // PY-1739
    doTestEnter("# foo <caret>bar", "# foo \n# <caret>bar");
  }

  @Test
  public void testEnterInPrefixString() {  // PY-5058
    doTestEnter("s = r'some <caret>string'", "s = r'some ' \\\n" +
                                            "    r'string'");
  }

  @Test
  public void testEnterInStringFormatting() {  // PY-7039
    doTestEnter("foo += \"fooba<caret>r\" % foo\n",
                """
                  foo += "fooba" \\
                         "r" % foo
                  """);
  }

  @Test
  public void testEnterInStatement() {
    doTestEnter("if a <caret>and b: pass", "if a \\\n        and b: pass");
  }

  @Test
  public void testEnterBeforeStatement() {
    doTestEnter("def foo(): <caret>pass", "def foo(): \n    pass");
  }

  @Test
  public void testEnterInParameterList() {
    doTestEnter("def foo(a,<caret>b): pass", "def foo(a,\n        b): pass");
  }

  @Test
  public void testEnterInTuple() {
    doTestEnter("for x in 'a', <caret>'b': pass", "for x in 'a', \\\n        'b': pass");
  }

  @Test
  public void testEnterInCodeWithErrorElements() {
    doTestEnter("z=1 <caret>2", "z=1 \n2");
  }

  @Test
  public void testEnterAtStartOfComment() {  // PY-1958
    doTestEnter("# bar\n<caret># foo", "# bar\n\n# foo");
  }

  @Test
  public void testEnterAtEndOfComment() {  // PY-1958
    doTestEnter("# bar<caret>\n# foo", "# bar\n\n# foo");
  }

  @Test
  public void testEnterAfterBackslash() {  // PY-1960
    doTestEnter("s = \\<caret>\n'some string'", "s = \\\n\n'some string'");
  }

  @Test
  public void testEnterBetweenCommentAndStatement() { // PY-1958
    doTestEnter("def test(a):\n <caret># some comment\n if a: return", "def test(a):\n \n # some comment\n if a: return");
  }

  @Test
  public void testEnterBetweenDecoratorAndFunction() {  // PY-1985
    doTestEnter("@foo\n<caret>def bar(x): pass", "@foo\n\ndef bar(x): pass");
  }

  @Test
  public void testEnterInSliceExpression() {  // PY-1992
    doTestEnter("a = some_list[<caret>slice_start:slice_end]", "a = some_list[\n    slice_start:slice_end]");
  }

  @Test
  public void testEnterInSubscriptionExpression() {  // PY-1992
    doTestEnter("a = some_list[<caret>slice_start]", "a = some_list[\n    slice_start]");
  }

  @Test
  public void testEnterBeforeComment() { // PY-2138
    doTestEnter("def x():\n    if foo():<caret>\n        #bar\n        baz()", "def x():\n    if foo():\n        \n        #bar\n        baz()");
  }

  @Test
  public void testEnterInEmptyFile() {  // PY-2194
    doTestEnter(" <caret>\n", " \n \n");
  }

  @Test
  public void testEnterInDocstring() {  // CR-PY-144
    doTestEnter(" def foo():\n  \"\"\" some comment<caret>\"\"\"\n  pass", " def foo():\n  \"\"\" some comment\n  \"\"\"\n  pass");
  }

  @Test
  public void testEnterStubInDocstring() {  // CR-PY-144
    py.get().runWithDocStringFormat(DocStringFormat.PLAIN, () -> doTestEnter("def foo():\n  \"\"\"<caret>", """
      def foo():
        ""\"
       \s
        ""\""""));
  }

  // PY-18486
  @Test
  public void testTripleQuotesThenEnterInsertsDocstring() {
    doDocStringTypingTest("\"\"\"\n", DocStringFormat.REST);
  }

  @Test
  public void testEnterDocStringStubInClass() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  @Test
  public void testEnterDocStringStubInFile() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  // PY-16656
  @Test
  public void testEnterDocStringStubInFunctionWithSelf() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  // PY-16656
  @Test
  public void testEnterDocStringStubInStaticMethodWithSelf() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  // PY-16828
  @Test
  public void testEnterDocStringStubWithStringPrefix() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  // PY-3421
  @Test
  public void testSpaceDocStringStubInFunction() {
    doDocStringTypingTest(" ", DocStringFormat.REST);
  }

  // PY-3421
  @Test
  public void testSpaceDocStringStubInFile() {
    doDocStringTypingTest(" ", DocStringFormat.REST);
  }

  // PY-3421
  @Test
  public void testSpaceDocStringStubInClass() {
    doDocStringTypingTest(" ", DocStringFormat.REST);
  }

  // PY-16765
  @Test
  public void testSectionIndentInsideGoogleDocString() {
    doDocStringTypingTest("\nparam", DocStringFormat.GOOGLE);
  }

  // PY-16765
  @Test
  public void testSectionIndentInsideGoogleDocStringCustomIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocStringTypingTest("\nparam", DocStringFormat.GOOGLE);
  }

  // PY-17183
  @Test
  public void testEnterDocstringStubWhenFunctionDocstringBelow() {
    doDocStringTypingTest("\n", DocStringFormat.GOOGLE);
  }

  // PY-17183
  @Test
  public void testEnterDocstringStubWhenClassDocstringBelow() {
    doDocStringTypingTest("\n", DocStringFormat.GOOGLE);
  }

  // PY-17183
  @Test
  public void testEnterNoDocstringStubWhenCodeExampleInDocstring() {
    doDocStringTypingTest("\n", DocStringFormat.GOOGLE);
  }

  // PY-15332
  @Test
  public void testEnterDocstringStubNoReturnTagForInit() {
    doDocStringTypingTest("\n", DocStringFormat.REST);
  }

  // PY-15532
  @Test
  public void testSpaceDocstringStubNoReturnSectionForInit() {
    final PyCodeInsightSettings codeInsightSettings = PyCodeInsightSettings.getInstance();
    final boolean oldInsertTypeDocStub = codeInsightSettings.INSERT_TYPE_DOCSTUB;
    codeInsightSettings.INSERT_TYPE_DOCSTUB = true;
    try {
      doDocStringTypingTest(" ", DocStringFormat.GOOGLE);
    }
    finally {
      codeInsightSettings.INSERT_TYPE_DOCSTUB = oldInsertTypeDocStub;
    }
  }

  @Test
  public void testEnterInString() {  // PY-1738
    doTestEnter("a = \"some <caret>string\"", "a = \"some \" \\\n" +
                                              "    \"string\"");
  }

  @Test
  public void testEnterInImportWithParens() {  // PY-2661
    doTestEnter("from django.http import (HttpResponse,<caret>)",
                "from django.http import (HttpResponse,\n" +
                "                         )");
  }

  @Test
  public void testEnterInKeyword() {
    doTestEnter("imp<caret>ort django.http",
                "imp\n" +
                "ort django.http");
  }

  @Test
  public void testEnterInIdentifier() {
    doTestEnter("import dja<caret>ngo.http",
                "import dja\n"+
                "ngo.http");
  }

  @Test
  public void testEnterAfterStringPrefix() {
    doTestEnter("r<caret>\"string\"",
                "r\n"+
                "\"string\"");
  }

  @Test
  public void testEnterInStringInParenth() {
    doTestEnter("a = (\"str<caret>ing\")",
                "a = (\"str\"\n" +
                "     \"ing\")");
  }

  @Test
  public void testEnterEscapedQuote() {
    doTestEnter("a = 'some \\<caret>' string'",
                "a = 'some \\'' \\\n" +
                "    ' string'");
  }
  @Test
  public void testEnterEscapedBackslash() {
    doTestEnter("a = 'some \\\\<caret> string'",
                "a = 'some \\\\' \\\n" +
                "    ' string'");
  }

  @Test
  public void testEnterAfterSlash() {
    doTestEnter("a = 'some \\<caret> string'",
                "a = 'some \\\n" +
                " string'");
  }

  @Test
  public void testStringFormatting() {
    doTestEnter("print (\"foo<caret> %s\" % 1)",
                "print (\"foo\"\n" +
                "       \" %s\" % 1)");
  }

  @Test
  public void testEndOfStringInParenth() {
    doTestEnter("print (\"foo\"<caret>\n" +
                "    \"bar\")",
                """
                  print ("foo"
                        \s
                      "bar")""");
  }

  @Test
  public void testSlashAfterSlash() {
    doTestEnter("a = a+\\<caret>b",
                "a = a+\\\n" +
                "    b");
  }

  @Test
  public void testComprehensionInReturn() {
    doTestEnter("def dbl():\n" +
                "    return (<caret>(a, a) for a in [])",
                """
                  def dbl():
                      return (
                          (a, a) for a in [])""");
  }

  @Test
  public void testParenthesizedInIf() {
    doTestEnter("if isinstance(bz_value, list) and <caret>(isinstance(bz_value[0], str)):\n" +
                "    pass",
                """
                  if isinstance(bz_value, list) and \\
                          (isinstance(bz_value[0], str)):
                      pass""");
  }

  @Test
  public void testEmptyStringInParenthesis() {
    doTestEnter("a = ('<caret>')",
                "a = (''\n" +
                "     '')");
  }

  @Test
  public void testEmptyStringInParenthesis2() {
    doTestEnter("a = (''\n" +
                "     <caret>'')",
                """
                  a = (''
                      \s
                       '')""");
  }

  @Test
  public void testBracesInString() {
    doTestEnter("a = 'test(<caret>)'",
                "a = 'test(' \\\n" +
                "    ')'");
  }

  @Test
  public void testEnterAfterDefKeywordInFunction() {
    doTestEnter("def <caret>func():\n" +
                "    pass",
                """
                  def \\
                          func():
                      pass""");
  }

  @Test
  public void testEnterBeforeColonInFunction() {
    doTestEnter("def func()<caret>:\n" +
                "    pass",
                """
                  def func()\\
                          :
                      pass""");
  }

  // PY-15469
  @Test
  public void testEnterBeforeArrowInFunction() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> doTestEnter("def func() <caret>-> int:\n" +
                                                               "    pass",
                                                                   """
                                                                     def func() \\
                                                                             -> int:
                                                                         pass"""));
  }

  // PY-15469
  @Test
  public void testEnterAfterArrowInFunction() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> doTestEnter("def func() -><caret> int:\n" +
                                                               "    pass",
                                                                   """
                                                                     def func() ->\\
                                                                             int:
                                                                         pass"""));
  }

  // PY-15469
  @Test
  public void testEnterDoesNotInsertSlashInsideArrow() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> doTestEnter("def func() -<caret>> int:\n" +
                                                               "    pass",
                                                                   """
                                                                     def func() -
                                                                     > int:
                                                                         pass"""));
  }

  private void doTestEnter(String before, final String after) {
    doTestEnter(before, after, false);
  }

  private void doTestEnter(String before, final String after, boolean parenthesiseOnEnter) {
    boolean initialValue = PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER;
    try {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = parenthesiseOnEnter;
      int pos = before.indexOf("<caret>");
      before = before.replace("<caret>", "");
      doTestTyping(before, pos, '\n');
      py.get().getFixture().checkResult(after);
    }
    finally {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = initialValue;
    }
  }



  // PY-21478
  @Test
  public void testContinuationIndentForFunctionArguments() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_ARGUMENTS = true;
    doTestEnter("func(<caret>)",
                """
                  func(
                          <caret>
                  )""");
  }

  // PY-20909
  @Test
  public void testContinuationIndentInEmptyListLiteral() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTestEnter("[<caret>]",
                """
                  [
                          <caret>
                  ]""");
  }

  // PY-20909
  @Test
  public void testContinuationIndentInEmptyDictLiteral() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTestEnter("{<caret>}",
                """
                  {
                          <caret>
                  }""");
  }

  // PY-20909
  @Test
  public void testContinuationIndentInEmptyTupleLiteral() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTestEnter("(<caret>)",
                """
                  (
                          <caret>
                  )""");
  }

  // PY-21840
  @Test
  public void testEditInjectedRegexpFragmentWithLongUnicodeEscape() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE,
                              "import re\n" +
                              "re.compile(ur'\\U00010000<caret>')");
    myFixture.type("t");
    myFixture.checkResult("import re\n" +
                          "re.compile(ur'\\U00010000t')");
  }

  // PY-21697
  @Test
  public void testTripleQuotesInsideTripleQuotedStringLiteral() {
    // TODO an extra quote is inserted due to PY-21993
    doTypingTest("'");
  }

  private String doTestTyping(final String text, final int offset, final char character) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, text);
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getEditor().getCaretModel().moveToOffset(offset);
      myFixture.type(character);
    });
    return myFixture.getDocument(file).getText();
  }

  private String doTestTyping(final String text, final int offset, final String characters) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, text);
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getEditor().getCaretModel().moveToOffset(offset);
      myFixture.type(characters);
    });
    return myFixture.getDocument(file).getText();
  }

  private void doTestTyping(@NotNull String before, @NotNull String typedText, @NotNull String after) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", before);
    myFixture.type(typedText);
    myFixture.checkResult(after);
  }

  private void doTypingTest(final char character) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = "editing/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.type(character);
    myFixture.checkResultByFile(testName + ".after.py");
  }

  private void doTypingTest(@NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = "editing/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.type(text);
    myFixture.checkResultByFile(testName + ".after.py");
  }

  private void doDocStringTypingTest(final String text, @NotNull DocStringFormat format) {
    py.get().runWithDocStringFormat(format, () -> doTypingTest(text));
  }

  @Test
  public void testFirstParamClassmethod() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamMetaClass() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamMetaNew() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamMetaSimple() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamSimpleInit() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamSimpleNew() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamSimple() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamStaticmethod() {
    doTypingTest('(');
  }

  @Test
  public void testFirstParamDuplicateColon() {  // PY-2652
    doTypingTest('(');
  }

  // PY-21269
  @Test
  public void testFirstParamMultipleMethods() {
    doTypingTest('(');
  }

  // PY-15240
  @Test
  public void testFirstParamSpacesInsideParentheses() {
    py.get().getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_PARENTHESES = true;
    doTypingTest('(');
  }

  // PY-15240
  @Test
  public void testFirstParamSpacesInsideEmptyParentheses() {
    py.get().getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_PARENTHESES = true;
    doTypingTest('(');
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamMetaClassInSameFile() {
    doTestTyping("""
                   class Meta(type):
                       pass

                   class SubMeta(Meta):
                       def f<caret>""", "(", """
                   class Meta(type):
                       pass

                   class SubMeta(Meta):
                       def f(cls):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamImportedMetaClass() {
    doTestTyping("""
                   from abc import ABCMeta

                   class Meta(ABCMeta):
                       def f<caret>""", "(", """
                   from abc import ABCMeta

                   class Meta(ABCMeta):
                       def f(cls):""");
  }

  // The handler reads only the current file. It gives "self" when a star import gives the metaclass.
  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamMetaClassFromStarImport() {
    doTestTyping("""
                   from abc import *

                   class Meta(ABCMeta):
                       def f<caret>""", "(", """
                   from abc import *

                   class Meta(ABCMeta):
                       def f(self):""");
  }

  // The handler reads only the current file. It gives "self" when another module re-exports the metaclass.
  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamMetaClassReExportedByAnotherModule() {
    py.get().getFixture().addFileToProject("meta.py", """
      from abc import ABCMeta
      """);
    doTestTyping("""
                   from meta import ABCMeta

                   class Meta(ABCMeta):
                       def f<caret>""", "(", """
                   from meta import ABCMeta

                   class Meta(ABCMeta):
                       def f(self):""");
  }

  // The handler reads only the current file. It gives "self" when another module declares the metaclass.
  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamMetaClassDeclaredInAnotherModule() {
    py.get().getFixture().addFileToProject("meta.py", """
      class Meta(type):
          pass
      """);
    doTestTyping("""
                   from meta import Meta

                   class SubMeta(Meta):
                       def f<caret>""", "(", """
                   from meta import Meta

                   class SubMeta(Meta):
                       def f(self):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamNewInImportedMetaClass() {
    doTestTyping("""
                   import abc

                   class Meta(abc.ABCMeta):
                       def __new__<caret>""", "(", """
                   import abc

                   class Meta(abc.ABCMeta):
                       def __new__(typ):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamAliasedClassmethodDecorator() {
    doTestTyping("""
                   from abc import abstractclassmethod as acm

                   class A:
                       @acm
                       def f<caret>""", "(", """
                   from abc import abstractclassmethod as acm

                   class A:
                       @acm
                       def f(cls):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamShadowedClassmethodDecorator() {
    doTestTyping("""
                   def classmethod(f):
                       return f

                   class A:
                       @classmethod
                       def f<caret>""", "(", """
                   def classmethod(f):
                       return f

                   class A:
                       @classmethod
                       def f(self):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamQualifiedClassmethodDecorator() {
    doTestTyping("""
                   import abc

                   class A:
                       @abc.abstractclassmethod
                       def f<caret>""", "(", """
                   import abc

                   class A:
                       @abc.abstractclassmethod
                       def f(cls):""");
  }

  @TestFor(issues = "PY-92734")
  @Test
  public void testFirstParamInitSubclass() {
    doTestTyping("""
                   class A:
                       def __init_subclass__<caret>""", "(", """
                   class A:
                       def __init_subclass__(cls):""");
  }

  @TestFor(issues = "PY-92748")
  @Test
  public void testFirstParamAfterTypeParameterList() {
    String text = """
      class C:
          def f[T]""";
    String expected = """
      class C:
          def f[T](self):""";
    fixme("PY-92748", AssertionError.class, "def f[T]()>",
          () -> assertEquals(expected, doTestTyping(text, text.length(), '(')));
  }

  // PY-21289
  @Test
  public void testPairedParenthesesMultipleCalls() {
    doTypingTest('(');
  }

  @Test
  public void testEnterBeforeString() {  // PY-3673
    doTestEnter("<caret>''", "\n''");
  }

  @Test
  public void testEnterInUnicodeString() {
    doTestEnter("a = u\"some <caret>text\"", "a = u\"some \" \\\n" +
                                         "    u\"<caret>text\"");
  }

  @Test
  public void testBackslashInParenthesis() {  // PY-5106
    doTestEnter("(\"some <caret>string\", 1)", "(\"some \"\n" +
                                               " \"string\", 1)");
  }

  // PY-15609
  @Test
  public void testEnterInStringInTupleWithoutParenthesis() {
    doTestEnter("def hello_world():\n" +
                "    return bar, 'so<caret>me'",
                """
                  def hello_world():
                      return bar, 'so' \\
                                  'me'""");
  }

  // PY-27178
  @Test
  public void testIncompleteFunctionTypeComment() {
    doTypingTest('.');
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteTupleLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteListLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteSetLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteDictLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteGluedStringLiteralInParentheses() {
    doTypingTest("\n'bar'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteListComprehension() {
    doTypingTest("\nfoo");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteSetComprehension() {
    doTypingTest("\nfoo");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteDictComprehension() {
    doTypingTest("\nfoo");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteParenthesizedGenerator() {
    doTypingTest("\nfoo");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteNestedListLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteNestedTupleLiteral() {
    doTypingTest("\n'baz'");
  }

  // PY-10972
  @Test
  public void testEnterInIncompleteNestedGluedStringInParentheses() {
    doTypingTest("\n'baz'");
  }

  @Test
  public void testTabOutFromStringLiteral() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    boolean savedValue = CodeInsightSettings.getInstance().TAB_EXITS_BRACKETS_AND_QUOTES;
    CodeInsightSettings.getInstance().TAB_EXITS_BRACKETS_AND_QUOTES = true;
    try {
      myFixture.configureByText(py.get().getTestName(true) + ".py",
                                "def some():\n" +
                                "    print<caret>");
      myFixture.type("(\"");
      myFixture.performEditorAction(IdeActions.ACTION_BRACE_OR_QUOTE_OUT);
      myFixture.checkResult("def some():\n" +
                            "    print(\"\"<caret>)");
      myFixture.performEditorAction(IdeActions.ACTION_BRACE_OR_QUOTE_OUT);
      myFixture.checkResult("def some():\n" +
                            "    print(\"\")<caret>");
    }
    finally {
      CodeInsightSettings.getInstance().TAB_EXITS_BRACKETS_AND_QUOTES = savedValue;
    }
  }

  // PY-31343
  @Test
  public void testInsertingColonRightBeforeParametersClosingParenthesisAtMultipleCarets() {
    doTestTyping("""
                   def alpha(foo<caret>):
                       pass

                   def bravo(foo<caret>):
                       pass""",
                 ":",
                 """
                   def alpha(foo:):
                       pass

                   def bravo(foo:):
                       pass""");
  }

  @Test
  public void testOverTypingColon() {
    doTestTyping("def func()<caret>: pass",
                 ":",
                 "def func():<caret> pass");
  }

  @Test
  public void testOverTypingColonInStringLiteral() {
    doTestTyping("s = 'def func()<caret>: pass'",
                 ":",
                 "s = 'def func():<caret>: pass'");
  }

  @Test
  public void testOverTypingColonInFStringFragment() {
    doTestTyping("s = f'{(lambda<caret>: 42)}'",
                 ":",
                 "s = f'{(lambda:<caret> 42)}'");
  }

  @Test
  public void testOverTypingFormatStartInFStringFragment() {
    doTestTyping("s = f'{42<caret>:3d}'",
                 ":",
                 "s = f'{42:<caret>:3d}'");
  }

  // PY-48009
  @Test
  public void testEnterAfterColonOfMatchStatementWithoutClauses() {
    doTypingTest('\n');
  }

  // PY-48009
  @Test
  public void testEnterAfterColonOfMatchStatementWithClauses() {
    doTypingTest('\n');
  }

  // PY-48009
  @Test
  public void testEnterAfterColonOfCaseClauseWithoutBody() {
    doTypingTest('\n');
  }

  // PY-48009
  @Test
  public void testEnterAfterColonOfCaseClauseWithBody() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInGroupPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInClassPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInSequencePattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInMappingPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInStringLiteralInsideGroupPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInStringLiteralInsideClassPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInStringLiteralInsideSequencePattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testNoBackslashOnEnterInStringLiteralInsideMappingPattern() {
    doTypingTest('\n');
  }

  // PY-49080
  @Test
  public void testBackslashOnEnterInTopLevelStringLiteralPattern() {
    doTestEnter("""
                  match x:
                      case 'foo<caret>bar':
                          pass
                  """,
                """
                  match x:
                      case 'foo' \\
                           '<caret>bar':
                          pass
                  """
                );
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsEnterBeforeExistingItem() {
    doTestEnter("""
                  with (<caret>foo() as baz,
                        foo() as bar
                  ):
                      pass""",
                """
                  with (
                      foo() as baz,
                        foo() as bar
                  ):
                      pass""");

    doTestEnter("""
                  with (
                      foo() as baz,<caret>foo() as bar
                  ):
                      pass""",
                """
                  with (
                      foo() as baz,
                      foo() as bar
                  ):
                      pass""");

    doTestEnter("with (foo() as baz,<caret>foo() as bar):\n" +
                "    pass",
                """
                  with (foo() as baz,
                        foo() as bar):
                      pass""");
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsEnterBeforeClosingParenthesis() {
    doTestEnter("""
                  with (foo(),\s
                        foo()<caret>):
                       pass""",
                """
                  with (foo(),\s
                        foo()
                        <caret>):
                       pass""");

    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = false;
    doTestEnter("""
                  with (
                      foo() as baz,
                      foo() as bar<caret>):
                      pass""",
                """
                  with (
                      foo() as baz,
                      foo() as bar
                  ):
                      pass""");

    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTestEnter("""
                  with (
                      foo() as baz,
                      foo() as bar<caret>):
                      pass""",
                """
                  with (
                      foo() as baz,
                      foo() as bar
                      ):
                      pass""");
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsEnterBeforeNonExistingItem() {
    doTestEnter("""
                  with (foo(),<caret>
                        bar()):
                      pass""",
                """
                  with (foo(),
                        <caret>
                        bar()):
                      pass""");

    doTestEnter("""
                  with (
                      foo(),<caret>
                      bar()
                  ):
                      pass""",
                """
                  with (
                      foo(),
                      <caret>
                      bar()
                  ):
                      pass""");
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsEnterBeforeComment() {
    doTestEnter("""
                  with (
                      foo(),<caret># comment
                      bar()
                  ):
                      pass""",
                """
                  with (
                      foo(),
                      <caret># comment
                      bar()
                  ):
                      pass""");

    doTestEnter("""
                  with (foo(),<caret># comment
                        bar()):
                      pass""",
                """
                  with (foo(),
                        <caret># comment
                        bar()):
                      pass""");
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsEnterBeforeStatementList() {
    doTestEnter("with (foo(), foo()):<caret>",
                "with (foo(), foo()):\n" +
                "    <caret>");
  }

  @Test
  public void testParenthesiseBinaryExpression() {
    doTestEnter(
      """
        x = a + b + <caret>c + d
        """,
      """
        x = (a + b +\s
             c + d)
        """, true);
  }

  @Test
  public void testParenthesiseImportStatement() {
    doTestEnter(
      """
        from collections import Hashable, Iterable, <caret>KeysView, Mapping, MutableMapping
        """,
      """
        from collections import (Hashable, Iterable,\s
                                 KeysView, Mapping, MutableMapping)
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testBackslashBeforeImportKeywordInFromImport() {
    doTestEnter(
      """
        from collections <caret>import Hashable, Iterable
        """,
      """
        from collections \\
            import Hashable, Iterable
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testParenthesiseImportStatementBeforeFirstName() {
    doTestEnter(
      """
        from collections import <caret>Hashable, Iterable
        """,
      """
        from collections import (
            Hashable, Iterable)
        """, true);
  }

  @Test
  public void testParenthesiseCallChain() {
    doTestEnter(
      """
        result = str.capitalize()<caret>.foo().bar().baz()
        """,
      """
        result = (str.capitalize()
                  .foo().bar().baz())
        """, true);
  }

  @Test
  public void testParenthesiseConditionalExpression() {
    doTestEnter(
      """
        x = 3 if a == 10 or<caret> b == 13 or c < 4 else 3
        """,
      """
        x = 3 if (a == 10 or
                  b == 13 or c < 4) else 3
        """, true);
  }

  @Test
  public void testParenthesiseTupleExpression() {
    doTestEnter(
      """
        for x in 'a',<caret> 'b', 'c':
            pass
        """,
      """
        for x in ('a',
                  'b', 'c'):
            pass
        """, true);
  }

  @Test
  public void testParenthesiseString() {
    doTestEnter(
      """
        s = "str<caret>ing"
        """,
      """
        s = ("str"
             "ing")
        """, true);
  }

  @Test
  public void testStringNotParenthesisedRepeatedly() {
    doTestEnter(
      """
        s = ("str<caret>ing")
        """,
      """
        s = ("str"
             "ing")
        """, true);
  }

  @Test
  public void testParenthesiseUnicodeString() {
    doTestEnter(
      """
        s = u"uni<caret>code"
        """,
      """
        s = (u"uni"
             u"code")
        """, true);
  }

  @Test
  public void testParenthesiseEscapedQuote() {
    doTestEnter(
      """
        a = 'some \\<caret>' string'
        """,
      """
        a = ('some \\''
             ' string')
        """, true);
  }

  @Test
  public void testParenthesiseSequencePattern() {
    doTestEnter(
      """
        match (1, 2):
            case int(),<caret> int():
                pass
        """,
      """
        match (1, 2):
            case (int(),
                  int()):
                pass
        """, true);
  }

  @Test
  public void testParenthesiseAttributeAccessInCallChain() {
    doTestEnter(
      """
        C().m().m().m()<caret>.attr
        """,
      """
        (C().m().m().m()
         .attr)
        """, true);
  }

  @Test
  public void testParenthesiseWithStatement() {
    doTestEnter(
      """
        with open('foo.txt') as foo, <caret>open('bar.txt') as bar:
            pass
        """,
      """
        with (open('foo.txt') as foo,\s
              open('bar.txt') as bar):
            pass
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testBackslashBeforeWithItems() {
    doTestEnter(
      """
        with<caret> open('foo.txt') as foo, open('bar.txt') as bar:
            pass
        """,
      """
        with\\
                open('foo.txt') as foo, open('bar.txt') as bar:
            pass
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testParenthesiseBinaryExpressionInWithStatementBody() {
    doTestEnter(
      """
        with f() as g: x = a + <caret>b
        """,
      """
        with f() as g: x = (a +\s
                            b)
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testBackslashBeforeImportKeywordInStarImport() {
    doTestEnter(
      """
        from collections <caret>import *
        """,
      """
        from collections \\
            import *
        """, true);
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testBackslashBeforeStarInStarImport() {
    doTestEnter(
      """
        from collections import <caret>*
        """,
      """
        from collections import \\
            *
        """, true);
  }

  // PY-61854
  @Test
  public void testEnterInsideTypeParameterListInTypeAliasStatement() {
    doTestEnter(
      """
        type myType[A, B, C,<caret> D, E, F] = None
        """,
      """
        type myType[A, B, C,
                    D, E, F] = None
        """);
  }

  // PY-61854
  @Test
  public void testEnterInsideTypeParameterListInFunctionDeclaration() {
    doTestEnter(
      """
        def foo[A, B, C,<caret> D, E, F]():
            pass
        """,
      """
        def foo[A, B, C,
                D, E, F]():
            pass
        """);
  }

  // PY-61854
  @Test
  public void testEnterInsideTypeParameterListInClassDeclaration() {
    doTestEnter(
      """
        class Clazz[A, B, C,<caret> D, E, F]:
            pass
        """,
      """
        class Clazz[A, B, C,
                    D, E, F]:
            pass
        """);
  }

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return py.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }
}
