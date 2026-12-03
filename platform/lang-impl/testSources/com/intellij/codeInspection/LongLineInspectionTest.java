// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection;

import com.intellij.codeInspection.longLine.LongLineInspection;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/platform/lang-impl/testData/codeInspection/longLine")
public class LongLineInspectionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testShortLine() {
    doTest("java");
  }

  @Test
  public void testLongLine() {
    doTest("java");
  }

  @Test
  public void testLongLineWithTabs() {
    doTest("java");
  }

  @Test
  public void testXmlLongLine() {
    doTest("xml");
  }

  @Test
  public void testPlain() {
    doTest("txt");
  }

  private void doTest(final String extension) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new LongLineInspection());
    myFixture.testHighlighting(true, false, false, myTestName + "." + extension);
  }
}
