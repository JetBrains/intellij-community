// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@SuppressWarnings("RegExpDuplicateCharacterInClass")
public class DuplicateCharacterInClassInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, DuplicateCharacterInClassInspection::new);

  @Test
  public void testPredefinedCharacterClass() {
    inspectionFixture.get().quickfixTest("[\\w-<warning descr=\"Duplicate predefined character class '\\w' inside character class\"><caret>\\w</warning>]",
                                         "[\\w-]", RegExpBundle.message("inspection.quick.fix.remove.duplicate.0.from.character.class", "\\w"));
  }

  @Test
  public void testQuoted() {
    inspectionFixture.get().highlightTest("[\\Qabc?*+.)<warning descr=\"Duplicate character ')' inside character class\">)</warning>]<warning descr=\"Duplicate character ']' inside character class\">]</warning>[<warning descr=\"Duplicate character ']' inside character class\">]</warning></w<warning descr=\"Duplicate character 'a' inside character class\">a</warning>rni<warning descr=\"Duplicate character 'n' inside character class\">n</warning>g>\\E]");
  }

  @Test
  public void testNotPosixCharacterClass() {
    inspectionFixture.get().highlightTest("[:xdig<warning descr=\"Duplicate character 'i' inside character class\">i</warning>t<warning descr=\"Duplicate character ':' inside character class\">:</warning>]+");
  }

  @Test
  public void testSpace() {
    inspectionFixture.get().quickfixAllTest("[ <warning descr=\"Duplicate character ' ' inside character class\"><caret> </warning><warning descr=\"Duplicate character ' ' inside character class\"> </warning>]", "[ ]");
  }
  
  @Test
  public void testNegatedClass() {
    inspectionFixture.get().highlightTest("[^a<warning descr=\"Duplicate character 'a' inside character class\">a</warning>]");
  }

  @Test
  public void testNestedClass() {
    inspectionFixture.get().highlightTest("[<[^<>]*>]*<[^<>]*");
  }
  
  @Test
  public void testIntersection() {
    inspectionFixture.get().highlightTest("[\\w<warning descr=\"Duplicate predefined character class '\\w' inside character class\">\\w</warning>&&[^_]]");
  }
}
