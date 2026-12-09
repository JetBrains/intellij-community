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
package com.intellij.grazie.spellchecker.inspection.quickfixes;

import com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixture;
import com.intellij.openapi.project.Project;
import com.intellij.spellchecker.quickfixes.ChangeTo;
import com.intellij.spellchecker.quickfixes.RenameTo;
import com.intellij.spellchecker.quickfixes.SaveTo;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixtureKt.spellcheckerInspectionFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class PlainTextSpellCheckerFixesTest {
  private static final String EXTENSION = ".txt";
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<SpellcheckerInspectionTestFixture> spellchecker =
    spellcheckerInspectionFixture(projectFixture, SpellCheckerFixesTestUtil.BASE_PATH);

  @Test
  public void testSimpleWordChangeTo() {
    SpellCheckerFixesTestUtil.doChangeToTest(spellchecker.get(), EXTENSION);
  }

  @Test
  public void testSeveralWordsChangeTo() {
    SpellCheckerFixesTestUtil.doChangeToTest(spellchecker.get(), EXTENSION);
  }

  @Test
  public void testJoinedWordsChangeTo() {
    SpellCheckerFixesTestUtil.doChangeToTest(spellchecker.get(), EXTENSION);
  }

  @Test
  public void testTypoInsideJoinedWordsChangeTo() {
    SpellCheckerFixesTestUtil.doChangeToTest(spellchecker.get(), EXTENSION);
  }

  @Test
  public void testSeveralJoinedTyposChangeTo() {
    SpellCheckerFixesTestUtil.doChangeToTest(spellchecker.get(), EXTENSION);
  }

  @Test
  public void testNoTypoChangeTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, ChangeTo.getFixName());
  }

  @Test
  public void testEmptyChangeTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, ChangeTo.getFixName());
  }

  @Test
  public void testEmptyRenameTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, RenameTo.getFixName(List.of()));
  }

  @Test
  public void testEmptySaveTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, SaveTo.getFixName());
  }

  @Test
  public void testNoTypoSaveTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, SaveTo.getFixName());
  }

  @Test
  public void testNoTypoRenameTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, RenameTo.getFixName(List.of()));
  }

  @Test
  public void testSimpleWordRenameTo() {
    SpellCheckerFixesTestUtil.doNoQuickFixTest(spellchecker.get(), EXTENSION, RenameTo.getFixName(List.of()));
  }
}
