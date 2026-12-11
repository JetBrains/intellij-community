// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.theoryinpractice.testng.inspection;

import com.intellij.openapi.application.PluginPathManager;
import com.intellij.testFramework.JavaInspectionFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import com.theoryinpractice.testng.util.TestNGUtil;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static com.intellij.testFramework.JavaInspectionFixtureKt.javaInspectionFixture;
import static com.intellij.testFramework.JavaInspectionFixtureKt.javaInspectionProjectFixture;

@TestApplication
public class UndeclaredTestsInspectionTest {
  private static final TestFixture<LightJavaProject> projectFixture = javaInspectionProjectFixture();

  private final TestFixture<JavaInspectionFixture> inspectionFixture =
    javaInspectionFixture(projectFixture, PluginPathManager.getPluginHomePath("testng") + "/testData/inspection");

  @DataProvider
  public Object[][] data() {
    return new Object[][]{{"declared"}, {"undeclared"}, {"packageDeclared"}, {"inSubPackage"}, {"incorrectSubPackage"}, {"packageNonDeclared"}, {"commented"}, {"commented1"}};
  }

  @Test(dataProvider = "data")
  public void doTest(final String name) {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      try {
        TestNGUtil.hasDocTagsSupport = true;
        inspectionFixture.get().doTest("undeclaredTests/" + name, new UndeclaredTestInspection());
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
  }

  /**
   * @see junit.framework.TestSuite warning
   */
  @org.junit.jupiter.api.Test
  public void test() {}
}
