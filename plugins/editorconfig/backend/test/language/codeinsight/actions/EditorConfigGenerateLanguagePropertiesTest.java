// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight.actions;

import com.intellij.editorconfig.common.syntax.EditorConfigLanguage;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.editorconfig.configmanagement.generate.EditorConfigGenerateLanguagePropertiesAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class EditorConfigGenerateLanguagePropertiesTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(
      PathManagerEx.getCommunityHomePath() + "/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/actions/generate/");
  }

  @Test
  public void testGenerateProperties() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String name = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(name + "_before" + ".editorconfig");
    EdtTestUtil.runInEdtAndWait(
      () -> EditorConfigGenerateLanguagePropertiesAction.generateProperties(myFixture.getProject(), myFixture.getEditor(), EditorConfigLanguage.INSTANCE));
    myFixture.checkResultByFile(name + "_after" + ".editorconfig");
  }
}
