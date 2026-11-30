// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext.inspections;

import com.intellij.restructuredtext.python.inspections.RestRoleInspection;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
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
 * User : catherine
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/plugins/restructuredtext/testData")
public class RestInspectionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testUndefinedRole() {
    doTest(RestRoleInspection.class);
  }

  @Test
  public void testHyperlinkAnnotator() {
    doTest();
  }

  @Test
  public void testFootnoteAnnotator() {
    doTest();
  }

  @Test
  public void testReferenceTargetAnnotator() {
    doTest();
  }

  private void doTest(Class<? extends RestInspection> inspection) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByFile("/inspections/" + testName + ".rst");
      if (inspection != null)
        myFixture.enableInspections(inspection);
      myFixture.checkHighlighting(true, false, false);
    });
  }

  private void doTest() {
    doTest(null);
  }
}
