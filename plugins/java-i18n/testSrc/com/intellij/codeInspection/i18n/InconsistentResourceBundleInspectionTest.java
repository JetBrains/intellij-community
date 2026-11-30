/*
 * Copyright 2000-2018 JetBrains s.r.o.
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
package com.intellij.codeInspection.i18n;

import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.DuplicatedPropertiesInspectionProvider;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.InconsistentPropertiesEndsInspectionProvider;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.InconsistentResourceBundleInspection;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.MissingTranslationsInspectionProvider;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.PropertiesKeysConsistencyInspectionProvider;
import com.intellij.codeInspection.i18n.inconsistentResourceBundle.PropertiesPlaceholdersInspectionProvider;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.testNameFixture;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class InconsistentResourceBundleInspectionTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaSourceRootCodeInsightFixture(
    projectFixture, PluginPathManager.getPluginHomePath("java-i18n") + "/testData/inspections/inconsistentResourceBundle");
  private final TestFixture<String> testName = testNameFixture(false);

  private final InconsistentResourceBundleInspection myInspection = new InconsistentResourceBundleInspection();

  @BeforeEach
  void setUp() {
    myInspection.disableAllProviders();
  }

  @AfterEach
  void tearDown() {
    myInspection.clearSettings();
  }

  @Test
  public void testInconsistentPlaceholders() {
    myInspection.enableProviders(PropertiesPlaceholdersInspectionProvider.class);
    doTest();
  }

  @Test
  public void testInconsistentValuesEnds() {
    myInspection.enableProviders(InconsistentPropertiesEndsInspectionProvider.class);
    doTest();
  }

  @Test
  public void testSimple() {
    myInspection.enableProviders(PropertiesKeysConsistencyInspectionProvider.class,
                                 MissingTranslationsInspectionProvider.class,
                                 DuplicatedPropertiesInspectionProvider.class);
    doTest();
  }

  private void doTest() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    runInEdtAndWait(() -> myFixture.testInspection(testName.get(), new GlobalInspectionToolWrapper(myInspection)));
  }
}
