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

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection;
import com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixture;
import com.intellij.spellchecker.quickfixes.ChangeTo;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.util.containers.ContainerUtil;

import java.io.File;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The quick fix checks of the spellchecker for a test data file of the test method.
 * The test data file has the name of the test method and the given extension.
 */
final class SpellCheckerFixesTestUtil {
  static final String BASE_PATH =
    SpellcheckerInspectionTestFixture.SPELLCHECKER_TEST_DATA_PATH + "inspection" + File.separator + "quickfixes";

  private SpellCheckerFixesTestUtil() {
  }

  private static void doChangeToTest(SpellcheckerInspectionTestFixture spellchecker, String extension, int toSelect) {
    CodeInsightTestFixture myFixture = spellchecker.getFixture();
    myFixture.configureByFile(getBeforeFile(spellchecker, extension));
    myFixture.enableInspections(GrazieSpellCheckingInspection.class);
    final IntentionAction intention = ContainerUtil.filter(
      myFixture.getAvailableIntentions(), (it) -> it.getFamilyName().equals(ChangeTo.getFixName())
    ).get(toSelect + 1);
    assertNotNull(intention, "cannot find quick fix");
    myFixture.launchAction(intention);
    myFixture.checkResultByFile(getResultFile(spellchecker, extension));
  }

  static void doNoQuickFixTest(SpellcheckerInspectionTestFixture spellchecker, String extension, String quickfix) {
    CodeInsightTestFixture myFixture = spellchecker.getFixture();
    myFixture.configureByFile(getBeforeFile(spellchecker, extension));
    myFixture.enableInspections(GrazieSpellCheckingInspection.class);
    assertNull(myFixture.getAvailableIntention(quickfix));
  }

  static void doChangeToTest(SpellcheckerInspectionTestFixture spellchecker, String extension) {
    doChangeToTest(spellchecker, extension, 0);
  }

  private static String getResultFile(SpellcheckerInspectionTestFixture spellchecker, String extension) {
    return spellchecker.getTestName(true) + ".after" + extension;
  }

  private static String getBeforeFile(SpellcheckerInspectionTestFixture spellchecker, String extension) {
    return spellchecker.getTestName(true) + extension;
  }
}
