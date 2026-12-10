// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@SuppressWarnings({"RegExpRedundantEscape", "RegExpDuplicateCharacterInClass"})
public class RedundantEscapeInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, testName -> {
    RegExpRedundantEscapeInspection inspection = new RegExpRedundantEscapeInspection();
    if (testName.endsWith("IgnoreSlashes")) inspection.ignoreEscapedForwardSlashes = true;
    return inspection;
  });

  @Test
  public void testSimple() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Redundant character escape '\\;' in RegExp\">\\;</warning>", ";", "Remove redundant escape");
  }

  @Test
  public void testCharacterClass() {
    inspectionFixture.get().highlightTest("<warning descr=\"Redundant character escape '\\-' in RegExp\">\\-</warning>[<warning descr=\"Redundant character escape '\\*' in RegExp\">\\*</warning>\\-\\[\\]\\\\<warning descr=\"Redundant character escape '\\+' in RegExp\">\\+</warning>]");
  }

  @Test
  public void testWhitespace() {
    inspectionFixture.get().highlightTest("a<warning descr=\"Redundant character escape '\\ ' in RegExp\">\\ </warning>b<warning descr=\"Redundant character escape '\\ ' in RegExp\">\\ </warning>c");
  }

  @Test
  public void testEscapedU() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Redundant character escape '\\u' in RegExp\">\\u</warning>", "u", "Remove redundant escape",
                                         RegExpFileType.forLanguage(EcmaScriptRegexpLanguage.INSTANCE));
  }

  @Test
  public void testPoundSign() {
    inspectionFixture.get().highlightTest("<warning descr=\"Redundant character escape '\\#' in RegExp\">\\#</warning>(?x)\\#");
  }

  @Test
  public void testCurlyBrace() {
    inspectionFixture.get().highlightTest("\\{TEST}", RegExpFileType.forLanguage(EcmaScriptRegexpLanguage.INSTANCE));
  }

  @Test
  public void testIgnoreSlashes() {
    inspectionFixture.get().highlightTest("\\/\\/\\/[\\/]");
  }
}
