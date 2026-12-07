// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.ide.DataManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class GenerateDTDTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }

  @Test
  public void test() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String basePath = "/codeInsight/generateDTD/";

    myFixture.configureByFile(basePath + "before1.xml");
    performAction();
    myFixture.checkResultByFile(basePath + "after1.xml");

    myFixture.configureByFile(basePath + "before2.xml");
    performAction();
    myFixture.checkResultByFile(basePath + "after2.xml");
  }

  private static void performAction() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionManager actionManager = ActionManager.getInstance();
      AnAction action = actionManager.getAction("GenerateDTD");

      action.actionPerformed(AnActionEvent.createFromAnAction(action, null, "", DataManager.getInstance().getDataContext()));
    });
  }
}
