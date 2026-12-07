// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties.codeInspection;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
public class UseEllipsisInPropertyInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/propertiesFile/ellipsis");
    myFixture.enableInspections(new UseEllipsisInPropertyInspection());
  }

  @Test
  public void testSimple() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(myFixture.getProject()).setDefaultCharsetForPropertiesFiles(null, StandardCharsets.UTF_8);
      UIUtil.dispatchAllInvocationEvents();
    });
    String filePath = "threeDots.properties";
    myFixture.configureByFile(filePath);

    List<IntentionAction> fixes = myFixture.getAllQuickFixes(filePath);
    IntentionAction fix = assertThat(fixes).singleElement().actual();
    myFixture.launchAction(fix);

    myFixture.checkResultByFile("threeDotsCorrect.properties");
  }
}
