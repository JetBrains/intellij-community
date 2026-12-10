// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.regexp.RegExpBundle;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.lang.regexp.inspection.RegExpInspectionFixtureKt.regExpInspectionFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public class UnnecessaryNonCapturingGroupInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, UnnecessaryNonCapturingGroupInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().quickfixTest("abc <warning descr=\"Unnecessary non-capturing group '(?:def)'\"><caret>(?:</warning>def) ghi",
                                         "abc def ghi",
                                         RegExpBundle.message("inspection.quick.fix.remove.unnecessary.non.capturing.group"));
  }

  @Test
  public void testNoWarnOnRegularGroup() {
    inspectionFixture.get().highlightTest("abc (def) ghi");
  }

  @Test
  public void testNoWarnOnAlternation() {
    inspectionFixture.get().highlightTest("aa(?:bb|bbb)cccc");
  }

  @Test
  public void testNoNonCapturingGroupWarnOnEmptyGroup() {
    inspectionFixture.get().highlightTest("<warning descr=\"Empty group\">(?:)</warning>");
  }

  @Test
  public void testNoWarnOnNestedClosure() {
    inspectionFixture.get().highlightTest("\\d{2}(?:\\d{3})?");
    inspectionFixture.get().highlightTest("\\d{2}(?:\\d{3}){2}");
    inspectionFixture.get().highlightTest("\\d{2}(?:\\d{3})+");
    inspectionFixture.get().highlightTest("\\d{2}(?:\\d{3})*");
  }

  @Test
  public void testTopLevelAlternation() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Unnecessary non-capturing group '(?:xx|xy)'\">(?:</warning>xx|xy)", "xx|xy",
                                         RegExpBundle.message("inspection.quick.fix.remove.unnecessary.non.capturing.group"));
  }

  @Test
  public void testSingleAtom() {
    inspectionFixture.get().quickfixTest("aaa<warning descr=\"Unnecessary non-capturing group '(?:b)'\">(?:<caret></warning>b)+aaa",
                                         "aaab+aaa",
                                         RegExpBundle.message("inspection.quick.fix.remove.unnecessary.non.capturing.group"));
  }

  @Test
  public void testCorrectEscaping() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Unnecessary non-capturing group '(?:[\\w-]+:)'\"><caret>(?:</warning>[\\w-]+:)[\\w-]+",
                                         "[\\w-]+:[\\w-]+",
                                         RegExpBundle.message("inspection.quick.fix.remove.unnecessary.non.capturing.group"));
  }
}