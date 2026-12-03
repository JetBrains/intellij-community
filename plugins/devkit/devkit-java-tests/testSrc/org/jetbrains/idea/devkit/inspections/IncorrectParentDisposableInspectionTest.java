// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.ComponentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;

@TestDataPath("$CONTENT_ROOT/testData/inspections/incorrectParentDisposable")
@TestApplication
public class IncorrectParentDisposableInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/incorrectParentDisposable", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-core-api", PathUtil.getJarPathForClass(Project.class));
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Disposer.class));
      moduleBuilder.addLibrary("platform-extensions", PathUtil.getJarPathForClass(ComponentManager.class));
    });

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(IncorrectParentDisposableInspection.class);
  }

  @Test
  public void testIncorrectDisposableProject() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(testName + ".java");
  }

  @Test
  public void testIncorrectDisposableApplication() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(testName + ".java");
  }

  @Test
  public void testIncorrectDisposableModule() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(testName + ".java");
  }
}
