// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@SuppressWarnings({"RegExpDuplicateAlternationBranch", "RegExpEmptyAlternationBranch"})
public class DuplicateAlternationBranchInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, DuplicateAlternationBranchInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Duplicate branch in alternation\">\\t<caret></warning>|<warning descr=\"Duplicate branch in alternation\">\\x09</warning>", "\\x09", "Remove duplicate branch");
  }

  @Test
  public void testMoreBranches() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Duplicate branch in alternation\">a{3}</warning>|<warning descr=\"Duplicate branch in alternation\">a<caret>{3,3}</warning>|b|c", "a{3}|b|c", "Remove duplicate branch");
  }

  @Test
  public void testOrderIrrelevant() {
    inspectionFixture.get().highlightTest("<warning descr=\"Duplicate branch in alternation\">[abc]</warning>|<warning descr=\"Duplicate branch in alternation\">[cba]</warning>");
  }

  @Test
  public void testEmptyBranches() {
    inspectionFixture.get().highlightTest("|||");
  }

  @Test
  public void testNoWarn() {
    inspectionFixture.get().highlightTest("([aeiou][^aeiou])*|([^aeiou][aeiou])*");
  }

  @Test
  public void testBrokenRange() {
    inspectionFixture.get().highlightTest("<warning descr=\"Duplicate branch in alternation\">[a-<error descr=\"'\\w' not allowed as end of range\">\\w</error>]</warning>|<warning descr=\"Duplicate branch in alternation\">[a-<error descr=\"'\\w' not allowed as end of range\">\\w</error>]</warning>");
  }
}
