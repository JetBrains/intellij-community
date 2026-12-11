// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.InspectionsBundle;
import com.intellij.codeInspection.MigrateToJavaLangIoInspection;
import com.intellij.java.JavaBundle;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class MigrateToJavaLangIoInspectionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST_WITH_LATEST_JDK);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUpTestDataPath() {
    codeInsightFixture.get().setTestDataPath(JavaTestUtil.getJavaTestDataPath() + "/inspection/migrateToJavaLangIo/");
  }

  @Test
  public void testPrintlnImplicitClass() {
    doTest("Replace with 'IO.println()'");
  }

  @Test
  public void testPrintRegularClass() {
    doTest("Replace with 'IO.print()'");
  }

  @Test
  public void testPrintArrayChar() {
    doNotFind(InspectionsBundle.message("fix.all.inspection.problems.in.file", JavaBundle.message("inspection.migrate.to.java.lang.io.name")));
  }

  @Test
  public void testPrintf() {
    doNotFind(InspectionsBundle.message("fix.all.inspection.problems.in.file", JavaBundle.message("inspection.migrate.to.java.lang.io.name")));
  }

  @Test
  public void testPrintStream() {
    doNotFind(InspectionsBundle.message("fix.all.inspection.problems.in.file", JavaBundle.message("inspection.migrate.to.java.lang.io.name")));
  }

  private void doNotFind(String message) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    MigrateToJavaLangIoInspection inspection = new MigrateToJavaLangIoInspection();
    myFixture.enableInspections(inspection);
    myFixture.testHighlighting(true, true, true, "before" + myFixture.getTestName(false) + ".java");
    IntentionAction intention = myFixture.getAvailableIntention(message);
    assertNull(intention);
  }

  private void doTest(String message) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new MigrateToJavaLangIoInspection());
    myFixture.testHighlighting(true, true, true, "before" + myFixture.getTestName(false) + ".java");
    IntentionAction intention = myFixture.findSingleIntention(message);
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.checkPreviewAndLaunchAction(intention);
      myFixture.checkResultByFile("after" + myFixture.getTestName(false) + ".java");
    });
  }
}