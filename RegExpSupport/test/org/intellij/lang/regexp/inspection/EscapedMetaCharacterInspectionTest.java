/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
public class EscapedMetaCharacterInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, EscapedMetaCharacterInspection::new);

  @Test
  public void testSimple() {
    inspectionFixture.get().quickfixTest("<warning descr=\"Escaped meta character '.'\">\\.</warning>", "[.]", "Replace with '[.]'");
  }

  @Test
  public void testNoWarn() {
    inspectionFixture.get().highlightTest("\\[\\^\\]");
  }

  @Test
  public void testHighlighting() {
    inspectionFixture.get().highlightTest("<warning descr=\"Escaped meta character '{'\">\\{</warning>" +
                                          "\\}" + // already has redundant character escape warning
                                          "<warning descr=\"Escaped meta character '('\">\\(</warning>" +
                                          "<warning descr=\"Escaped meta character ')'\">\\)</warning>" +
                                          "<warning descr=\"Escaped meta character '.'\">\\.</warning>" +
                                          "<warning descr=\"Escaped meta character '*'\">\\*</warning>" +
                                          "<warning descr=\"Escaped meta character '+'\">\\+</warning>" +
                                          "<warning descr=\"Escaped meta character '?'\">\\?</warning>" +
                                          "<warning descr=\"Escaped meta character '|'\">\\|</warning>" +
                                          "<warning descr=\"Escaped meta character '$'\">\\$</warning>");
  }
}
