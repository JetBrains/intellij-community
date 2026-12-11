/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.theoryinpractice.testng.inspection;

import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.testNameFixture;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class ConvertJUnitInspectionTest {
  private static final TestFixture<Project> projectFixture =
    javaSharedModuleProjectFixture(LanguageLevel.JDK_1_7, TestNGInspectionTestUtil::setUpConversionModule);

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PluginPathManager.getPluginHomePath("testng") + "/testData/junit");
  private final TestFixture<String> testName = testNameFixture(false);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(new JUnitConvertTool());
  }

  @Test
  public void testClass() {
    doTestWithPreview();
  }

  @Test
  public void testFail() {
    doTestWithPreview();
  }

  @Test
  public void testUnaryAssertions() {
    doTestWithPreview();
  }

  @Test
  public void testBinaryAssertions() {
    doTestWithPreview();
  }

  @Test
  public void testIncompatible() {
    doTestWithPreview();
  }

  @Test
  public void testDelta() {
    doTestWithPreview();
  }

  private void doTestWithPreview() {
    TestNGInspectionTestUtil.doTestWithPreview(codeInsightFixture.get(), testName.get(), "Convert TestCase to TestNG");
  }
}
