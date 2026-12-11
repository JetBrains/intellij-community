// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.theoryinpractice.testng.inspection;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.siyeh.ig.testFrameworks.AssertWithoutMessageInspection;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public class AssertsWithoutMessagesTestNGInspectionTest {
  private static final TestFixture<Project> projectFixture =
    javaSharedModuleProjectFixture(LanguageLevel.JDK_1_7, TestNGInspectionTestUtil::addTestNGLibrary);

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaSourceRootCodeInsightFixture(
    projectFixture, PluginPathManager.getPluginHomePath("testng") + "/testData/inspection/asserts_without_messages/");

  @Test
  public void testInspection() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(AssertWithoutMessageInspection.class);
    myFixture.testHighlighting("AssertsWithoutMessages.java");
  }

  @Test
  public void testQuickFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import org.testng.annotations.Test;
      import static org.testng.Assert.*;
      class TestCase {
          @Test
          public void test() {
              <warning descr="'assertEquals()' without message"><caret>assertEquals</warning>(1, 1);
          }
      }""");
    myFixture.enableInspections(AssertWithoutMessageInspection.class);
    myFixture.testHighlighting(true, false, false);

    final IntentionAction intention = myFixture.getAvailableIntention("Add error message");
    assertNotNull(intention);
    runInEdtAndWait(() -> {
      myFixture.launchAction(intention);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    });
    myFixture.checkResult("""
                            import org.testng.annotations.Test;
                            import static org.testng.Assert.*;
                            class TestCase {
                                @Test
                                public void test() {
                                    assertEquals(1, 1, "<caret>");
                                }
                            }""");
  }
}