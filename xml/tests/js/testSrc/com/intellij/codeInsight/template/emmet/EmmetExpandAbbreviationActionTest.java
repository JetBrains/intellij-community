// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template.emmet;

import com.intellij.application.options.emmet.EmmetOptions;
import com.intellij.codeInsight.template.impl.TemplateSettings;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class EmmetExpandAbbreviationActionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private int myExpandShortcut;

  @BeforeEach
  void setUp() {
    myExpandShortcut = EmmetOptions.getInstance().getEmmetExpandShortcut();
  }

  @AfterEach
  void tearDown() {
    EmmetOptions.getInstance().setEmmetExpandShortcut(myExpandShortcut);
  }
  
  @Test
  public void testExpandWithCustomShortcut() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EmmetOptions.getInstance().setEmmetExpandShortcut(TemplateSettings.CUSTOM_CHAR);
    myFixture.configureByText(HtmlFileType.INSTANCE, "div.class*2<caret>");
    myFixture.performEditorAction(IdeActions.ACTION_EXPAND_LIVE_TEMPLATE_CUSTOM);

    EdtTestUtil.runInEdtAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    myFixture.checkResult("<div class=\"class\"></div>\n" +
                          "<div class=\"class\"></div>");
  }
  
  @Test
  public void testDoNotExpandWithCustomShortcut() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(HtmlFileType.INSTANCE, "div.class*2<caret>");
    myFixture.performEditorAction(IdeActions.ACTION_EXPAND_LIVE_TEMPLATE_CUSTOM);
    myFixture.checkResult("div.class*2<caret>");
  }
}
