/*
 * Copyright 2000-2014 JetBrains s.r.o.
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
package com.intellij.lang.properties;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class PropertiesUtilTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testBaseNameWithoutLocale() {
    assertBaseNameEquals("property-file.properties", "property-file");
  }

  @Test
  public void testBaseNameWithLocale() {
    assertBaseNameEquals("property-file_en._fr.asd_ru.properties", "property-file_en._fr.asd");
  }

  @Test
  public void testBaseNameWithoutLocaleWithAdditionalExtension() {
    assertBaseNameEquals("property-file.utf8.properties", "property-file.utf8");
  }

  @Test
  public void testBaseNameWithLocaleWithAdditionalExtension() {
    assertBaseNameEquals("property-file_fr.file_en.utf8.properties", "property-file_fr.file.utf8");
  }

  @Test
  public void testBaseNameWithLongLocale() {
    assertBaseNameEquals("property_latin.properties", "property_latin");
  }

  @Test
  public void testBaseNameWithCountryAndVariant() {
    assertBaseNameEquals("property-file_fr.file_en_GB_UNIX.utf8.properties", "property-file_fr.file.utf8");
  }

  @Test
  public void testBaseNameWithCountry() {
    assertBaseNameEquals("property-file_fr.file_en_GB.utf8.properties", "property-file_fr.file.utf8");
  }

  @Test
  public void testBaseName() {
    assertBaseNameEquals("Base_Properties.utf8.properties", "Base_Properties.utf8");
  }

  private void assertBaseNameEquals(final String propertyFileName, final String expectedBaseName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.configureByText(propertyFileName, "");
    final String actualBaseName = ReadAction.computeBlocking(() -> ResourceBundleManager.getInstance(myFixture.getProject()).getBaseName(file));
    assertEquals(expectedBaseName, actualBaseName);
  }
}
