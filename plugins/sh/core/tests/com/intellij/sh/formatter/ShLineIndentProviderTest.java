// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.formatter;

import com.intellij.openapi.project.Project;
import com.intellij.sh.ShTestData;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class ShLineIndentProviderTest {
  private static final String FILE_EXTENSION = ".sh";
  private static final String AFTER_FILE_EXTENSION = ".after.sh";
  private static final char KEY_ENTER = '\n';
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(ShTestData.getTestDataPath() + "/formatter");
  }

  @Test public void testShebang()               { doTest(); }
  @Test public void testEmptyFunction()         { doTest(); }
  @Test public void testFunctionWithBody()      { doTest(); }
  @Test public void testFunctionBodyEnd()       { doTest(); }
  @Test public void testEmptyIf()               { doTest(); }
  @Test public void testIfWithElif()            { doTest(); }
  @Test public void testIfWithElse()            { doTest(); }
  @Test public void testIfEnd()                 { doTest(); }
  @Test public void testWhile()                 { doTest(); }
  @Test public void testUntil()                 { doTest(); }
  @Test public void testFor()                   { doTest(); }
  @Test public void testCaseClause()            { doTest(); }
  @Test public void testCaseEnd()               { doTest(); }
  @Test public void testCasePattern()           { doTest(); }
  @Test public void testIndentAtBeginOfFile()   { doTest(); }
  @Test public void testInternationalization()  { doTest(); }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = myTestName;
    myFixture.configureByFile(testName + FILE_EXTENSION);
    myFixture.type(KEY_ENTER);
    myFixture.checkResultByFile(testName + AFTER_FILE_EXTENSION);
  }
}