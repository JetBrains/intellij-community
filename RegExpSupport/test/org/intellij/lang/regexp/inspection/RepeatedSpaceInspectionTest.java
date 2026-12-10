// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.lang.regexp.inspection;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.regexp.RegExpFileType;
import org.intellij.lang.regexp.ecmascript.EcmaScriptRegexpLanguage;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.lang.regexp.inspection.RegExpInspectionFixtureKt.regExpInspectionFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
@SuppressWarnings({"RegExpRepeatedSpace", "RegExpRedundantEscape", "RegExpDuplicateCharacterInClass"})
public class RepeatedSpaceInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, RepeatedSpaceInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().highlightTest("<warning descr=\"2 consecutive spaces in RegExp\">  </warning>");
  }

  @Test
  public void testIgnoreQuoted() {
    inspectionFixture.get().highlightTest("\\Q     \\E");
  }

  @Test
  public void testIgnoreInClass() {
    inspectionFixture.get().highlightTest("[   ]");
  }

  @Test
  public void testIgnoreInClass2() {
    inspectionFixture.get().highlightTest(" [ -x]");
  }

  @Test
  public void testReplacement() {
    inspectionFixture.get().quickfixTest("<warning descr=\"5 consecutive spaces in RegExp\">     </warning>", " {5}", "Replace with ' {5}'");
  }

  @Test
  public void testReplacement2() {
    inspectionFixture.get().quickfixTest("\\Q     \\E<warning descr=\"3 consecutive spaces in RegExp\">   <caret></warning>", "\\Q     \\E {3}", "Replace with ' {3}'");
  }

  @Test
  public void testEscapedWhitespace() {
    inspectionFixture.get().quickfixTest("<warning descr=\"3 consecutive spaces in RegExp\"><caret>\\   </warning>", " {3}", "Replace with ' {3}",
                                         RegExpFileType.forLanguage(EcmaScriptRegexpLanguage.INSTANCE));
  }

  @Test
  public void testNoStringIndexOutOfBoundsException() {
    inspectionFixture.get().highlightTest("<error descr=\"Illegal/unsupported escape sequence\">\\</error>");
  }

  @Test
  public void testNoStringIndexOutOfBoundsException2() {
    inspectionFixture.get().highlightTest("<error descr=\"Illegal/unsupported escape sequence\">\\c</error>");
  }
}
