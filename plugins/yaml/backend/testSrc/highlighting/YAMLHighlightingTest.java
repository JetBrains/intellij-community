// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.highlighting;

import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.yaml.inspections.YAMLDuplicatedKeysInspection;
import org.jetbrains.yaml.inspections.YAMLRecursiveAliasInspection;
import org.jetbrains.yaml.inspections.YAMLUnresolvedAliasInspection;
import org.jetbrains.yaml.inspections.YAMLUnusedAnchorInspection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLHighlightingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/highlighting/data/";
  }

  @Test
  public void testBlockScalarHeaderError() {
    doTest();
  }

  @Test
  public void testMultipleAnchorsError() {
    doTest();
  }

  @Test
  public void testMultipleTagsError() {
    doTest();
  }

  @Test
  public void testUnresolvedAlias() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLUnresolvedAliasInspection.class);
    doTest();
  }

  @Test
  public void testRecursiveAlias() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLRecursiveAliasInspection.class);
    doTest();
  }

  @Test
  public void testDuplicatedKeys() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLDuplicatedKeysInspection.class);
    doTest();
  }

  @Test
  public void testUnusedAnchors() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLUnusedAnchorInspection.class);
    doTest();
  }

  @Test
  public void testSameLineComposedValue() {
    doTest();
  }

  @Test
  public void testInvalidBlockChildren() {
    doTest();
  }

  @Test
  public void testInvalidIndent() {
    doTest();
  }

  @Test
  public void testWebUrls() {
    doTest(true);
  }

  private void doTest() {
    doTest(false);
  }

  private void doTest(boolean checkInfos) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(true, checkInfos, false, PlatformTestUtil.getTestName(testMethodName, true) + ".yml");
  }
}
