// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInspection.ProblematicWhitespaceInspection;
import com.intellij.lang.LangBundle;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;

@TestApplication
public class PropertiesProblematicWhitespaceInspectionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testTabInPropertyContinuationLine() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    CommonCodeStyleSettings.IndentOptions indentOptions =
      CodeStyle.getSettings(myFixture.getProject()).getIndentOptions(PropertiesFileType.INSTANCE);
    boolean savedUseTab = indentOptions.USE_TAB_CHARACTER;
    indentOptions.USE_TAB_CHARACTER = false;
    try {
      myFixture.enableInspections(new ProblematicWhitespaceInspection());
      myFixture.configureByText("X.properties", """
        <warning descr="File 'X.properties' uses tabs for indentation">key=first\\
        \tsecond</warning>""");
      myFixture.testHighlighting(true, false, false);
      myFixture.launchAction(myFixture.findSingleIntention(LangBundle.message("problematic.whitespace.reformat.quickfix")));
      myFixture.checkResult("""
        key=first\\
            second""");
    }
    finally {
      indentOptions.USE_TAB_CHARACTER = savedUseTab;
    }
  }
}
