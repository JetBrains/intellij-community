// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.theoryinpractice.testng.inspection;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Comparing;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.util.PathUtil;
import junit.framework.TestCase;
import org.jetbrains.annotations.NonNls;
import org.testng.annotations.AfterMethod;

import java.io.File;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Sets up the module of the TestNG inspection tests and runs the quick fix of an inspection on the test data files.
 */
final class TestNGInspectionTestUtil {
  @NonNls private static final String BEFORE = "before";
  @NonNls private static final String AFTER = "after";

  private TestNGInspectionTestUtil() {
  }

  /**
   * Adds the TestNG jar to the module as the library {@code testng}.
   */
  static void addTestNGLibrary(Module module) {
    addLibrary(module, "testng", PathUtil.getJarPathForClass(AfterMethod.class));
  }

  /**
   * Adds the JUnit and TestNG jars to the module and sets the language level of the module to 1.5.
   */
  static void setUpConversionModule(Module module) {
    addLibrary(module, "junit", PathUtil.getJarPathForClass(TestCase.class));
    addTestNGLibrary(module);
    IdeaTestUtil.setModuleLanguageLevel(module, LanguageLevel.JDK_1_5);
  }

  /**
   * Opens {@code before<testName>.java}, checks the preview of the action with the text {@code actionName}, launches it,
   * and compares the result with {@code after<testName>.java}.
   */
  static void doTestWithPreview(JavaCodeInsightTestFixture fixture, String testName, String actionName) {
    IntentionAction resultAction = getAction(fixture, testName, actionName);
    runInEdtAndWait(() -> fixture.checkPreviewAndLaunchAction(resultAction));
    fixture.checkResultByFile(AFTER + testName + ".java");
  }

  private static IntentionAction getAction(JavaCodeInsightTestFixture fixture, String testName, String actionName) {
    IntentionAction resultAction = null;
    for (IntentionAction action : fixture.getAvailableIntentions(BEFORE + testName + ".java")) {
      if (Comparing.strEqual(action.getText(), actionName)) {
        resultAction = action;
        break;
      }
    }
    assertNotNull(resultAction, "action isn't found");
    return resultAction;
  }

  private static void addLibrary(Module module, String name, String jarPath) {
    File jar = new File(jarPath);
    PsiTestUtil.addLibrary(module, name, jar.getParent(), jar.getName());
  }
}