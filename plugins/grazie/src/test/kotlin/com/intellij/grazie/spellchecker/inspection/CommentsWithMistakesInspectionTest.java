/*
 * Copyright 2000-2013 JetBrains s.r.o.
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
package com.intellij.grazie.spellchecker.inspection;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixtureKt.spellcheckerInspectionFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Ekaterina Shliakhovetskaja
 */
@TestApplication
public class CommentsWithMistakesInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<SpellcheckerInspectionTestFixture> spellchecker = spellcheckerInspectionFixture(
    projectFixture, SpellcheckerInspectionTestFixture.SPELLCHECKER_TEST_DATA_PATH + "/inspection/commentsWithMistakes"
  );

  @Test
  public void testJava() {
    spellchecker.get().doTest("SPITest1.java");
  }

  @Test
  public void testJavaWithTurkishLocale() {
    Locale locale = Locale.getDefault();
    try {
      Locale.setDefault(new Locale("tr", "TR"));
      spellchecker.get().doTest("SPITest2.java");
    }
    finally {
      Locale.setDefault(locale);
    }
  }

  @Test
  public void testXml() {
    spellchecker.get().doTest("A.xml");
  }

  @Test
  public void testHtml() {
    spellchecker.get().doTest("test.html");
  }

  @Test
  public void testTxt() {
    spellchecker.get().doTest("test.txt");
  }

  @Test
  public void testLongTxt() {
    spellchecker.get().doTest("longTest.txt");
  }
}
