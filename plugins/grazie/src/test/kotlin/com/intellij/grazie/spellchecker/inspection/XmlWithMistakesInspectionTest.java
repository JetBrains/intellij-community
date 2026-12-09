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

import static com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixtureKt.spellcheckerInspectionFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Ekaterina Shliakhovetskaja
 */
@TestApplication
public class XmlWithMistakesInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<SpellcheckerInspectionTestFixture> spellchecker = spellcheckerInspectionFixture(
    projectFixture, SpellcheckerInspectionTestFixture.SPELLCHECKER_TEST_DATA_PATH + "inspection/xmlWithMistakes"
  );

  @Test
  public void testXml() {
    spellchecker.get().doTest("test.xml");
  }

  @Test
  public void testCharacterData() {
    spellchecker.get().doTest("test.html");
  }

  @Test
  public void testKnownAttributes() {
    spellchecker.get().doTest("attributes.html");
  }

  @Test
  public void testXsdEnumerations() {
    // "evenodd" is correct word in SVG, because it is known enumeration option in SVG
    spellchecker.get().doTest("enumerations.svg");
  }

  @Test
  public void testDataUrl() {
    spellchecker.get().doTest("dataUrl.svg");
  }

  @Test
  public void testLinkIntegrity() {
    spellchecker.get().doTest("htmlIntegrity.html");
  }
}
