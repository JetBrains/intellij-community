// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInspection.ex.QuickFixWrapper;
import com.intellij.compiler.CompilerReferenceService;
import com.intellij.compiler.inspection.ChangeSuperClassFix;
import com.intellij.compiler.inspection.FrequentlyUsedInheritorInspection;
import com.intellij.openapi.util.Pair;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixtureKt.compilerAwareCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SkipSlowTestLocally
@TestApplication
public class FrequentlyUsedInheritorInspectionTest {
  private final TestFixture<CompilerAwareCodeInsightFixture> compiler =
    compilerAwareCodeInsightFixture(JavaTestUtil.getJavaTestDataPath() + "/inspection/smartInheritance/", LanguageLevel.JDK_1_8);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    CompilerReferenceService.getInstance(compiler.get().getFixture().getProject());
    compiler.get().installCompiler();
    compiler.get().getFixture().enableInspections(FrequentlyUsedInheritorInspection.class);
  }

  //test inspection

  @Test
  public void testRelevantClassShowed() {
    doTest(Pair.create("B", 12));
  }

  @Test
  public void testAnonymousClasses() {
    doTest(Pair.create("B", 7));
  }

  @Test
  public void testAnonymousClassesInStats() {
    doTest(Pair.create("A", 6));
  }

  @Test
  public void testAbstractClass() {
    doTest(Pair.create("B", 7));
  }

  @Test
  public void testNoCompletionForAbstractClasses() {
    assertEmptyResult();
  }

  @Test
  public void testNoMoreThanMaxCountIntentions() {
    doTest(FrequentlyUsedInheritorInspection.MAX_RESULT);
  }

  private void assertEmptyResult() {
    doTest();
  }

  //test fixes

  @Test
  public void testFixClassAndClass() {
    doTestQuickFix("extends 'B'");
  }

  @Test
  public void testFixClassAndClass2() {
    doTestQuickFix("extends 'B'");
  }

  @Test
  public void testFixClassAndInterface() {
    doTestQuickFix("extends 'B'");
  }

  private void doTest(final Pair<String, Integer>... expectedResults) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFile(testName + ".java");
    compiler.get().rebuildProject();

    final Set<Pair<String, Integer>> actualSet = new HashSet<>();

    for (Pair<String, Integer> pair : expectedResults) {
      IntentionAction action = myFixture.findSingleIntention("Make extends '" + pair.getFirst());
      IntentionAction intentionAction = IntentionActionDelegate.unwrap(action);
      ChangeSuperClassFix changeSuperClassFix = ObjectUtils.tryCast(QuickFixWrapper.unwrap(intentionAction), ChangeSuperClassFix.class);
      if (changeSuperClassFix != null) {
        actualSet.add(Pair.create(changeSuperClassFix.getNewSuperClass().getQualifiedName(), changeSuperClassFix.getInheritorCount()));
      }
    }
    final Set<Pair<String, Integer>> expectedSet = ContainerUtil.newHashSet(expectedResults);
    assertEquals(actualSet, expectedSet);
  }

  private void doTest(final int expectedSize) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFile(testName + ".java");
    compiler.get().rebuildProject();

    List<IntentionAction> actions = myFixture.filterAvailableIntentions("Make extends '");

    assertEquals(expectedSize, actions.size());
  }

  private void doTestQuickFix(String hintSuffix) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFile(testName + ".java");
    compiler.get().rebuildProject();

    List<IntentionAction> fixes = myFixture.filterAvailableIntentions("Make " + hintSuffix);
    IntentionAction fix = assertThat(fixes).singleElement().actual();
    EdtTestUtil.runInEdtAndWait(() -> myFixture.launchAction(fix));
    myFixture.checkResultByFile(testName + "_after.java");
  }
}
