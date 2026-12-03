// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.intention;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.yaml.inspections.YAMLDuplicatedKeysInspection;
import org.jetbrains.yaml.inspections.YAMLUnusedAnchorInspection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.List;
import java.util.Optional;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLIntentionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/intention/data/";
  }

  @Test
  public void testDeleteDuplicatedKey() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLDuplicatedKeysInspection.class);
    doTest("Remove key");
  }

  @Test
  public void testDeleteAnchor1() {
    doDeleteAnchorTest();
  }

  @Test
  public void testDeleteAnchor2() {
    doDeleteAnchorTest();
  }

  @Test
  public void testDeleteAnchor3() {
    doDeleteAnchorTest();
  }

  private void doDeleteAnchorTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(YAMLUnusedAnchorInspection.class);
    doTest("Remove anchor");
  }

  private void doTest(@NotNull String intentionName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".yml");
    IntentionAction quickFix = findIntention(intentionName);
    myFixture.launchAction(quickFix);
    myFixture.checkResultByFile(testName + ".txt");
  }

  @NotNull
  private IntentionAction findIntention(@NotNull String name) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    List<IntentionAction> intentions = myFixture.getAvailableIntentions();
    Optional<IntentionAction> intention =
      intentions.stream().filter(it -> it.getText().contains(name)).findFirst();
    assert intention.isPresent();
    return intention.get();
  }
}
