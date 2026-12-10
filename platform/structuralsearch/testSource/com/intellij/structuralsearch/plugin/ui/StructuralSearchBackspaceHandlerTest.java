// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.structuralsearch.plugin.ui;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public class StructuralSearchBackspaceHandlerTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testRemoveDollar() {
    doTest("$<caret>$", "");
  }

  @Test
  public void testDollarAtEnd() {
    doTest("fistfullof$<caret>", "fistfullof<caret>");
  }

  @Test
  public void testOddDollar() {
    doTest("$hello$<caret>$", "$hello<caret>$");
  }

  private void doTest(@NotNull String before, @NotNull String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, before);
    final Editor editor = myFixture.getEditor();
    editor.putUserData(SubstitutionShortInfoHandler.CURRENT_CONFIGURATION_KEY, new SearchConfiguration());
    myFixture.type("\b");
    myFixture.checkResult(after);
  }
}