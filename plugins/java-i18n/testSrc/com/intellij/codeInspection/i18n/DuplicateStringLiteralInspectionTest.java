// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.i18n;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.duplicateStringLiteral.DuplicateStringLiteralInspection;
import com.intellij.java.i18n.JavaI18nBundle;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.testNameFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class DuplicateStringLiteralInspectionTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture(
    LanguageLevel.JDK_1_7, module -> ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations));

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaSourceRootCodeInsightFixture(
    projectFixture, PluginPathManager.getPluginHomePath("java-i18n") + "/testData/inspections/duplicateStringLiteral/");
  private final TestFixture<String> testName = testNameFixture(false);

  private final DuplicateStringLiteralInspection myInspection = new DuplicateStringLiteralInspection();

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(myInspection);
  }

  @Test
  public void testPropertyKey() {
    myInspection.IGNORE_PROPERTY_KEYS = true;
    try {
      codeInsightFixture.get().testHighlighting("PropertyKey.java");
    } finally {
      myInspection.IGNORE_PROPERTY_KEYS = false;
    }
  }

  @Test
  public void testBatchApplication() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final List<IntentionAction> fixes = myFixture.getAllQuickFixes("ApplyRenameForWholeFile.java");
    fixes
      .stream()
      .filter(i -> JavaI18nBundle.message("inspection.duplicates.replace.family.quickfix").equals(i.getFamilyName()))
      .forEach(action -> {
        myFixture.launchAction(action);
        runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
      });
    myFixture.checkResultByFile("ApplyRenameForWholeFileAfter.java");
  }

  @Test
  public void testInvalidForwardReference() {
    doTestFix();
  }

  @Test
  public void testRemoveRedundantQualifier() {
    doTestFix();
  }

  private void doTestFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName.get() + ".java");
    final IntentionAction fix = myFixture.findSingleIntention("Replace");
    assertNotNull(fix);
    myFixture.launchAction(fix);
    runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
    myFixture.checkResultByFile(testName.get() + "After.java");
  }
}
