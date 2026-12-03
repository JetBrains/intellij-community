// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.lookup.impl;

import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import javax.swing.JList;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class LookupTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testLookupSize() {
    codeInsightFixture.get().configureByText("test.txt", "");
    EdtTestUtil.runInEdtAndWait(() -> {
      int smallWidth = getLookupWidth("Short");
      int longWidth = getLookupWidth("A long long long long long long text");
      assertTrue(longWidth > smallWidth, longWidth + "<=" + smallWidth);
    });
  }

  private int getLookupWidth(String string) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    LookupImpl lookup = (LookupImpl)LookupManager.getInstance(myFixture.getProject()).showLookup(
      myFixture.getEditor(),
      LookupElementBuilder.create(string)
    );
    JList<?> list = lookup.getList();
    list.setSize(1, 1); // Make it visible
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    int width = lookup.cellRenderer.getLookupTextWidth();
    lookup.hide();
    return width;
  }
}
