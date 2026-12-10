// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.lang.regexp.inspection.RegExpInspectionFixtureKt.regExpInspectionFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
@SuppressWarnings("RegExpRedundantEscape")
public class SingleCharAlternationInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, SingleCharAlternationInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().highlightTest("<warning descr=\"Single character alternation in RegExp\">a|b|c|d</warning>");
  }

  @Test
  public void testSimpleCharacterClass() {
    inspectionFixture.get().highlightTest("<warning descr=\"Single character alternation in RegExp\">\\d|a</warning>");
  }

  @Test
  public void testNoWarn() {
    inspectionFixture.get().highlightTest("a|b|cc|d");
  }

  @Test
  public void testNoWarnNoException() {
    inspectionFixture.get().highlightTest("(?i)x|y");
  }

  @Test
  public void testNoWarnOnDot() {
    inspectionFixture.get().highlightTest(".|\\r|\\n");
  }

  @Test
  public void testQuickfix() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Single character alternation in RegExp\">x|y|z</warning>", "[xyz]", "Replace with '[xyz]'");
  }

  @Test
  public void testRemoveNonCapturingGroup() {
    inspectionFixture.get().quickfixTest("(?:<warning descr=\"Single character alternation in RegExp\">k<caret>|l|m</warning>)", "[klm]", "Replace with '[klm]'");
  }

  @Test
  public void testRemoveEscaping() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Single character alternation in RegExp\">\\^|\\å|\\{|\\\\|\\[</warning>", "[\\^å{\\\\\\[]", "Replace with '[\\^å{\\\\\\[]'");
  }

  @Test
  public void testEscapes() {
    inspectionFixture.get().quickfixTest("(<warning descr=\"Single character alternation in RegExp\">\\.|<caret>\\[|]|\\(|\\)|\\{|}|\\^|\\?|\\*|\\||\\+|-|\\$</warning>)ab",
                                         "([.\\[\\](){}^?*|+\\-$])ab", "Replace with '[.\\[\\](){}^?*|+\\-$]'");
  }

  @Test
  public void testRedundantEscapeReplacement() {
    inspectionFixture.get().quickfixTest("(<warning descr=\"Single character alternation in RegExp\">\\[<caret>|\\]</warning>)", "([\\[\\]])", "Replace with '[\\[\\]]");
  }

  @Test
  public void testRedundantEscapeReplacement2() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Single character alternation in RegExp\">\\+|\\-|\\*|/|=|<|>|\\[|\\]|\\.|,|:|;|\\(|\\^</warning>",
                                         "[+\\-*/=<>\\[\\].,:;(^]",
                                         "Replace with '[+\\-*/=<>\\[\\].,:;(^]'");
  }
}
