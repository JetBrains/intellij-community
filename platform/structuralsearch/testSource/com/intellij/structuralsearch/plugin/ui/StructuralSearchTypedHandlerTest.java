// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
public class StructuralSearchTypedHandlerTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testNoSelection() {
    doTest("<caret>aaa\nbbb\n\n", "$<caret>$aaa\nbbb\n\n");
  }

  @Test
  public void testTypeOver() {
    doTest("$X<caret>$", "$X$<caret>");
  }

  @Test
  public void testMultipleCarets() {
    doTest("$c<caret>$ <caret> ", "$c$<caret> $<caret>$ ");
  }

  @Test
  public void testSurroundSelection() {
    doTest("<selection>bla<caret></selection> no class",
           "$<selection>bla<caret></selection>$ no class");
  }

  @Test
  public void testCombined() {
    doTest("$x<caret>$ y<caret>z <selection>abc<caret></selection>",
           "$x$<caret> y$<caret>$z $<selection>abc<caret></selection>$");
  }

  @Test
  public void testOneDollar() {
    doTest("asdf<caret>$asdf", "asdf$<caret>$asdf");
  }

  @Test
  public void testOddDollar1() {
    doTest("<caret>ba$", "$<caret>ba$");
  }

  @Test
  public void testOddDollar2() {
    doTest("$ietske<caret>", "$ietske$<caret>");
  }

  @Test
  public void testTabs() {
    doTest("\t\t<caret>", "\t\t$<caret>$");
  }

  private void doTest(@NotNull String before, @NotNull String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, before);
    final Editor editor = myFixture.getEditor();
    editor.putUserData(SubstitutionShortInfoHandler.CURRENT_CONFIGURATION_KEY, new SearchConfiguration());
    myFixture.type("$");
    myFixture.checkResult(after);
  }
}