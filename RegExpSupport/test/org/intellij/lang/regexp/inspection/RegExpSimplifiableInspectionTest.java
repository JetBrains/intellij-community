// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection;

import com.intellij.codeInspection.CommonQuickFixBundle;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.intellij.lang.regexp.RegExpFileType;
import org.intellij.lang.regexp.ecmascript.EcmaScriptRegexpLanguage;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.lang.regexp.inspection.RegExpInspectionFixtureKt.regExpInspectionFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public class RegExpSimplifiableInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, RegExpSimplifiableInspection::new);

  @Test
  public void testRedundantRange() {
    doTest("[ah-hz]", 2, 3, "h", "[ahz]");
  }

  @Test
  public void testNegatedDigit() {
    doTest("[^\\d]", "\\D");
  }

  @Test
  public void testNegatedDigitRange() {
    inspectionFixture.get().highlightTest("[^0-9]"); // no warn; replacing with \D is not equivalent in Unicode context
  }

  @Test
  public void testNegatedWordClassCharExpression() {
    inspectionFixture.get().highlightTest("[^0-9a-zA-Z_]"); // no warn; replacing with \W is not equivalent in Unicode context
  }

  @Test
  public void testDigitRange() {
    inspectionFixture.get().highlightTest("[^0-9abc]"); // no warn; replacing with [^\dabc] is not equivalent in Unicode context
  }

  @Test
  public void testDigitRange2() {
    inspectionFixture.get().highlightTest("[0-9abc]"); // no warn; replacing with \d is not equivalent in Unicode context
  }

  @Test
  public void testIntersection() {
    inspectionFixture.get().highlightTest("^[\\p{ASCII}&&[^@]]+@[\\p{ASCII}&&[^@]]+$");
    inspectionFixture.get().highlightTest("[\\W&&\\S]");
  }

  @Test
  public void testIncomplete() {
    inspectionFixture.get().highlightTest(".{<EOLError descr=\"Number expected\"></EOLError>");
  }

  @Test
  public void testSingleElementClass() {
    doTest("[a]", "a");
  }

  @Test
  public void testNoWarnSingleElementClass() {
    inspectionFixture.get().highlightTest("[.]");
  }
  
  @Test
  public void testNoWarnBrokenCode() {
    //noinspection RegExpDuplicateCharacterInClass
    inspectionFixture.get().highlightTest("[[]<EOLError descr=\"Unclosed character class\"></EOLError>");
  }
  
  @Test
  public void testClosingBracket() {
    doTest("[]]", "]");
  }

  @Test
  public void testSimpleDigitRange() {
    inspectionFixture.get().highlightTest("[0-9]"); // no warn; replacing with \d is not equivalent in Unicode context
  }

  @Test
  public void testWordCharClassExpression() {
    inspectionFixture.get().highlightTest("[0-9a-zA-Z_]"); // no warn; replacing with \w is not equivalent in Unicode context
  }

  @Test
  public void testProperty() {
    doTest("\\p{IsDigit}", "\\d");
  }

  @Test
  public void testStarToPlusNoWarm() {
    inspectionFixture.get().highlightTest("bba*c");
  }

  @Test
  public void testStarToPlusNoWarn2() {
    inspectionFixture.get().highlightTest("b(a)(a)*c");
  }

  @Test
  public void testStarToPlus() {
    doTest("baa*c", 1, 3, "a+", "ba+c");
  }

  @Test
  public void testSingleRepetition() {
    inspectionFixture.get().quickfixTest("a<weak_warning descr=\"'{1}' is redundant\"><caret>{1}</weak_warning>",
                                         "a", CommonQuickFixBundle.message("fix.remove", "{1}"));
  }

  @Test
  public void testSimplifiableRange1() {
    doTest("a{0,1}", 1, 5, "?", "a?");
  }

  @Test
  public void testSimplifiableRange2() {
    doTest("a{1,}", 1, 4, "+", "a+");
  }

  @Test
  public void testSimplifiableRange3() {
    doTest("a{0,}", 1, 4, "*", "a*");
  }

  @Test
  public void testFixedRepetitionRange() {
    doTest("a{3,3}", 1, 5, "{3}", "a{3}");
  }

  @Test
  public void testSinglePosixBracketExpressionInClass() {
    //noinspection RegExpDuplicateCharacterInClass,RegExpRedundantNestedCharacterClass
    inspectionFixture.get().highlightTest("[[:upper:]]", RegExpFileType.forLanguage(EcmaScriptRegexpLanguage.INSTANCE));
  }

  private void doTest(@Language("RegExp") String code, @Language("RegExp") String replacement) {
    doTest(code, 0, code.length(), replacement, replacement);
  }

  private void doTest(@Language("RegExp") String code, int offset, int length,
                      String replacement,
                      @Language("RegExp") String result) {
    final String suspect = code.substring(offset, offset + length);
    @Language("RegExp") final String warning =
      code.substring(0, offset) + "<weak_warning descr=\"'" + suspect + "' can be simplified to '" + replacement + "'\"><caret>" +
      suspect + "</weak_warning>" + code.substring(offset + length);
    inspectionFixture.get().quickfixTest(warning, result, CommonQuickFixBundle.message("fix.replace.with.x", replacement));
  }
}
