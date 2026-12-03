// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.structure;

import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.StructureViewComponentTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.yaml.structureView.YAMLAliasResolveNodeProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import javax.swing.tree.TreePath;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLStructureTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/structure/data/";
  }


  @Test
  public void testAnchorsAndAliases() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".yml");
    doStructureTest(testName, false);
    doStructureTest(testName, true);
  }

  private void doStructureTest(String testName, boolean resolveAliases) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    StructureViewComponentTestUtil.testStructureView(myFixture, svc -> {
      svc.setActionActive(YAMLAliasResolveNodeProvider.ID, resolveAliases);
      PlatformTestUtil.expandAll(svc.getTree());
      PlatformTestUtil.waitForPromise(svc.select(svc.getTreeModel().getCurrentEditorElement(), false));
      TreePath leadPath = svc.getTree().getLeadSelectionPath();
      String print = PlatformTestUtil.print(svc.getTree(), false);

      String suffix = resolveAliases ? "resolved" : "unresolved";
      PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + testName + "." + suffix + ".txt",
                              print + "\n\nLeadPath: " + leadPath);
    });
  }
}
