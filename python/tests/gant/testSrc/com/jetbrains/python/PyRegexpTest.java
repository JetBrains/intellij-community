// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.lexer.Lexer;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.regexp.PythonRegexpParserDefinition;
import com.jetbrains.python.codeInsight.regexp.PythonVerboseRegexpLanguage;
import com.jetbrains.python.codeInsight.regexp.PythonVerboseRegexpParserDefinition;
import com.jetbrains.python.fixtures.PyLexerTestCase;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.intellij.lang.regexp.inspection.RegExpRedundantEscapeInspection;
import org.intellij.lang.regexp.inspection.RegExpSimplifiableInspection;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyModuleByTestNameFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/regexp")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
public class PyRegexpTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> py2ModuleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private static final TestFixture<Module> py3ModuleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(pyModuleByTestNameFixture(name -> name.endsWith("Py3") ? py3ModuleFixture : py2ModuleFixture));

  @Test
  public void testUnicodePy3() {
    doTestHighlighting();
  }

  @Test
  public void testCommentModeWhitespace() {
    py.get().getFixture().enableInspections(new RegExpSimplifiableInspection());
    doTestHighlighting();
  }

  @Test
  public void testLookbehind() {
    doTestHighlighting();
  }

  @Test
  public void testConditional() {
    doTestHighlighting();
  }
  
  @Test
  public void testCharacterClasses() {
    doTestHighlighting();
  }

  @Test
  public void testRedundantEscape() {
    py.get().getFixture().enableInspections(new RegExpRedundantEscapeInspection());
    doTestHighlighting();
  }

  @Test
  public void testCountedQuantifier() {
    py.get().getFixture().enableInspections(new RegExpSimplifiableInspection());
    doTestHighlighting();
  }

  @Test
  public void testNotEmptyGroup() { // PY-14381
    doTestHighlighting();
  }
  
  @Test
  public void testNonSimplifiableCharacterClass() {
    py.get().getFixture().enableInspections(new RegExpSimplifiableInspection());
    doTestHighlighting("""
                           import re
                           re.compile("[[]")""");
  }

  @Test
  public void testNestedCharacterClasses() {  // PY-2908
    doTestHighlighting();
  }

  @Test
  public void testNestedCharacterClassesLexer() {
    doTestLexer("[][]", "CLASS_BEGIN", "CHARACTER", "CHARACTER", "CLASS_END");
  }

  @Test
  public void testNestedCharacterClasses2() {  // PY-2908
    doTestHighlighting();
  }

  @Test
  public void testOctal() {  // PY-2906
    doTestHighlighting();
  }

  @Test
  public void testBraceInPythonCharacterClass() {  // PY-1929
    doTestHighlighting();
  }

  @Test
  public void testNegatedBraceInCharacterClass() {
    doTestLexer("[^][]", "CLASS_BEGIN", "CARET", "CHARACTER", "CHARACTER", "CLASS_END");
  }

  @Test
  public void testDanglingMetacharacters() {  // PY-2430
    doTestHighlighting();
  }

  @Test
  public void testVerbose() {
    Lexer lexer = new PythonVerboseRegexpParserDefinition().createLexer(py.get().getProject());
    PyLexerTestCase.doLexerTest("# abc", lexer, "COMMENT");
  }

  @Test
  public void testRedundantEscapeSingleQuote() {  // PY-5027
    doTestHighlighting();
  }

  @Test
  public void testBraceCommaN() {  // PY-8304
    doTestHighlighting();
  }

  @Test
  public void testVerboseAsKwArg() {  // PY-8143
    doTestHighlighting();
  }

  @Test
  public void testVerboseEscapedHash() {  // PY-6545
    doTestHighlighting();
  }

  @Test
  public void testDoubleOpenCurly() {  // PY-8252
    doTestHighlighting();
  }

  @Test
  public void testReSubNotRegexp() {  // PY-11069
    doTestHighlighting();
  }

  @Test
  public void testSingleStringRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         re.search('<caret>.*bar',
                                   'foobar')
                         """,
                       ".*bar");
  }

  // PY-11057
  @Test
  public void testAdjacentStringRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         re.search('<caret>.*()'
                                   'abc',
                                   'foo')
                         """,
                       ".*()abc");
  }

  @Test
  public void testParenthesizedStringRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         re.search((('<caret>foo')), 'foobar')
                         """,
                       "foo");
  }

  @Test
  public void testConcatStringRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         re.search('<caret>(.*' + 'bar)' + 'baz', 'foobar')
                         """,
                       "(.*bar)baz");
  }

  @Test
  public void testConcatStringWithValuesRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         def f(x, y):
                             re.search('<caret>.*(' + x + ')' + y, 'foo')
                         """,
                       ".*(missing_value)missing_value");
  }

  @Test
  public void testPercentFormattingRegexpAutoInjection() {
    doTestInjectedText("""
                         import re\s

                         def f(x, y):
                             re.search('<caret>.*%s-%d' % (x, y), 'foo')
                         """,
                       ".*missing_value-missing_value");
  }

  @Test
  public void testNewStyleFormattingRegexpAutoInjection() {
    doTestInjectedText("""
                         import re

                         def f(x, y):
                             re.search('<caret>.*{foo}-{}'.format(x, foo=y), 'foo')
                         """,
                       ".*missing_value-missing_value");
  }

  @Test
  public void testNewStyleFormattingEndsWithConstant() {
    doTestInjectedText("""
                         import re

                         def f(**kwargs):    re.search('<caret>(foo{bar}baz$)'.format(**kwargs), 'foo')
                         """,
                       "(foomissing_valuebaz$)");
  }

  // PY-21493
  @Test
  public void testFStringSingleStringRegexpFragmentFirst() {
    doTestInjectedText("""
                         import re

                         re.search(rf'{42}.<caret>*{42}', 'foo')""", "missing_value.*missing_value");
  }

  // PY-21493
  @Test
  public void testFStringSingleStringRegexpFirstFragmentInMiddle() {
    doTestInjectedText("""
                         import re

                         re.search(rf'<caret>.*{42}.*{42}', 'foo')""", ".*missing_value.*missing_value");
  }

  // PY-21493
  @Test
  public void testFStringMultiStringRegexp() {
    doTestInjectedText("""
                         import re

                         re.search(rf'<caret>.*{42}'
                                   r'.*{42}.*'
                                   rf'{42}.*', 'foo')""", ".*missing_value.*{42}.*missing_value.*");
  }

  // PY-21493
  @Test
  public void testFStringSingleStringIncompleteFragment() {
    doTestInjectedText("""
                         import re

                         re.search(rf'<caret>.*{42.*', 'foo')""", ".*missing_value");
  }

  // PY-21493
  @Test
  public void testFStringSingleStringNestedFragments() {
    doTestInjectedText("""
                         import re

                         re.search(rf'<caret>.*{42:{42}}.*{42}', 'foo')""", ".*missing_value.*missing_value");
  }

  // PY-18881
  @Test
  public void testVerboseSyntaxWithShortFlag() {
    final PsiElement element =
      doTestInjectedText("""
                           import re

                           re.compile(""\"
                           .* # <caret>comment
                           ""\", re.I | re.M | re.X)""",
                         "\n.* # comment\n");
    assertEquals(PythonVerboseRegexpLanguage.INSTANCE, element.getLanguage());
  }

  // PY-16404
  @Test
  public void testFullmatchPy3() {
    doTestInjectedText("import re\n" +
                       "re.fullmatch(\"<caret>\\w+\", \"string\"",
                       "\\w+");
  }

  @TestFor(issues="PY-61777")
  @Test
  public void testPossessiveQuantifierSupportedPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () ->
      doTestHighlighting("""
                           import re
                           re.compile("a++ b*+ c?+")""")
    );
  }

  @TestFor(issues="PY-61777")
  @Test
  public void testPossessiveQuantifierUnsupportedPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () ->
      doTestHighlighting("""
                           import re
                           re.compile("a+<error descr="Nested quantifier in regexp">+</error> b*<error descr="Nested quantifier in regexp">+</error> c?<error descr="Nested quantifier in regexp">+</error>")""")
    );
  }

  @TestFor(issues="PY-61777")
  @Test
  public void testAtomicGroupSupportedPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () ->
      doTestHighlighting("""
                           import re
                           re.compile("(?>a+)")""")
    );
  }

  @TestFor(issues="PY-61777")
  @Test
  public void testAtomicGroupUnsupportedPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () ->
      doTestHighlighting("""
                           import re
                           re.compile("<error descr="Atomic groups are not supported in this regex dialect">(?>a+)</error>")""")
    );
  }

  @TestFor(issues="PY-35730")
  @Test
  public void testGroupNameIsValidIdentifier() {
    //noinspection NonAsciiCharacters
    doTestHighlighting(
      """
        import re
        re.compile("(?P<水>水)")  # non-ascii is a valid group name, a warning will be reported by `NonAsciiCharactersInspection`
        re.compile("(?P<𝕏>水)")  # ok character outside the BMP
        
        # broken case IJPL-217664
        # re.compile("(?Perror descr="Invalid group name">😀</error>>水)")  # bad character outside the BMP
        
        re.compile("(?P<<error descr="Group name expected"> </error>a>水)")
        re.compile("(?P<<error descr="Group name expected">0</error>a>水)")
        re.compile("(?P<<error descr="Invalid group name">a$b</error>>水)")
        """);
  }

  @NotNull
  private PsiElement doTestInjectedText(@NotNull String text, @NotNull String expected) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(myFixture.getProject());
    return ReadAction.computeBlocking(() -> {
      final PsiLanguageInjectionHost host = languageManager.getInjectionHost(py.get().getElementAtCaret());
      assertNotNull(host);
      final List<Pair<PsiElement, TextRange>> files = languageManager.getInjectedPsiFiles(host);
      assertNotNull(files);
      assertFalse(files.isEmpty());
      final PsiElement injected = files.get(0).getFirst();
      assertEquals(expected, injected.getText());
      return injected;
    });
  }

  private void doTestHighlighting() {
    py.get().getFixture().testHighlighting(true, false, true, "regexp/" + py.get().getTestName(true) + ".py");
  }

  private void doTestHighlighting(String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("test.py", text);
    myFixture.testHighlighting(true, false, true, "test.py");
  }

  private void doTestLexer(final String text, String... expectedTokens) {
    Lexer lexer = new PythonRegexpParserDefinition().createLexer(py.get().getProject());
    PyLexerTestCase.doLexerTest(text, lexer, expectedTokens);
  }
}
