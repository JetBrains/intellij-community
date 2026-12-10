// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
@SuppressWarnings("RegExpUnexpectedAnchor")
public class UnexpectedAnchorInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, UnexpectedAnchorInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().highlightTest("<warning descr=\"Anchor '$' in unexpected position\">$</warning><warning descr=\"Anchor '^' in unexpected position\">^</warning>");
  }

  @Test
  public void testAZ() {
    inspectionFixture.get().highlightTest("\n<warning descr=\"Anchor '\\A' in unexpected position\">\\A</warning><warning descr=\"Anchor '\\Z' in unexpected position\">\\Z</warning>\n");
  }

  @Test
  public void testPatternBranchClosure() {
    inspectionFixture.get().highlightTest("<warning descr=\"Anchor '$' in unexpected position\">$</warning>(\\d+|a)<warning descr=\"Anchor '^' in unexpected position\">^</warning>");
  }

  @Test
  public void testNoWarn() {
    inspectionFixture.get().highlightTest("^$");
    inspectionFixture.get().highlightTest("\n^$\n");
  }

  @Test
  public void testCommentMode() {
    inspectionFixture.get().highlightTest("""
                    (?x)
                    # comment
                    ^impedance""");
  }

  @Test
  public void testIDEA184428() {
    inspectionFixture.get().highlightTest("\\(\\s*<=\\s*;\\s*`<warning descr=\"Anchor '$' in unexpected position\">$</warning>\"SeqNo\"\\s*;\\s*-?\\d+j\\s*\\)s");
  }
}
