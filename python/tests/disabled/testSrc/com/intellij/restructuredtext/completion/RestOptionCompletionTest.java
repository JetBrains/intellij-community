// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext.completion;

import com.intellij.codeInsight.lookup.LookupElement;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * User : catherine
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/plugins/restructuredtext/testData")
public class RestOptionCompletionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testFootnote() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String filePath = "/completion/option/footnote.rst";
    LookupElement[] items = EdtTestUtil.runInEdtAndGet(() -> {
      myFixture.configureByFiles(filePath);
      return myFixture.completeBasic();
    });
    assertNotNull(items);
    assertEquals(0, items.length);
  }

  @Test
  public void testImage() {
    doTest();
  }

  @Test
  public void testOutsideDirective() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String filePath = "/completion/option/outside.rst";
    LookupElement[] items = EdtTestUtil.runInEdtAndGet(() -> {
      myFixture.configureByFiles(filePath);
      return myFixture.completeBasic();
    });
    assertNotNull(items);
    assertEquals(0, items.length);
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String path = "/completion/option/" + testName;
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByFile(path + ".rst");
      myFixture.completeBasic();
      myFixture.checkResultByFile(path + ".after.rst");
    });
  }
}
