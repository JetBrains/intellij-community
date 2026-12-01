// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties;

import com.intellij.java.injection.InjectedLanguageTestUtil;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * Checks that a {@code # language=} comment injects the language into the value of the next property.
 */
@TestApplication
public class PropertiesCommentInjectionTest {
  private static final String TEST_DATA_PATH = PluginPathManager.getPluginHomePath("properties") + "/tests/testData/propertiesFile/injection";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    codeInsightFixture.get().setTestDataPath(TEST_DATA_PATH);
  }

  @Test
  public void testCommentInjection() { doTest(); }

  @Test
  public void testCommentInjectionTop() { doTest(); }

  private void doTest() {
    CodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByFile(testName + ".properties");
    String parseTree = ReadAction.computeBlocking(() -> InjectedLanguageTestUtil.toParseTreeText(fixture.getFile()));
    PlatformTestUtil.assertSameLinesWithFile(TEST_DATA_PATH + "/" + testName + ".txt", parseTree);
  }
}
