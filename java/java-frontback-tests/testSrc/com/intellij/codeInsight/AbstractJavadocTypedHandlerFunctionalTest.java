// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.PathJavaTestUtil;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

public abstract class AbstractJavadocTypedHandlerFunctionalTest {
  private static final String BASE_PATH = "/codeInsight/editorActions/javadocTypedHandler/";

  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUpJavadocTypedHandlerTest(TestInfo testInfo) {
    codeInsightFixture.get().setTestDataPath(PathJavaTestUtil.getCommunityJavaTestDataPath());
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testEmptyTag() {
    doTest('>');
  }

  @Test
  public void testComment() {
    doTest('>');
  }

  @Test
  public void testCodeTag() {
    doTest('>');
  }

  @Test
  public void testTypeParam() {
    doTest('>');
  }

  @Test
  public void testDocTagStart() {
    doTest('@');
  }

  @Test
  public void testMarkdownReference() {
    doTest('>');
  }

  @Test
  public void testMarkdownLink() {
    doTest('>');
  }

  private void doTest(char typedChar) {
    CodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByFile(BASE_PATH + testName + ".java");
    fixture.type(typedChar);
    fixture.checkResultByFile(BASE_PATH + testName + "_after.java");
  }
}
