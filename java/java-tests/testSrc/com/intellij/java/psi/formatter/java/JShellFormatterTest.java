// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.formatter.java;

import com.intellij.ide.highlighter.JShellFileType;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;

public class JShellFormatterTest extends LightJavaCodeInsightFixtureTestCase {
  public void testTopLevelSnippetIndentation() {
    String before = """
      int value = 1;
      if (value > 0) {
      value++;
      }
      void run() {
      value++;
      }
      """;
    String after = """
      int value = 1;
      if (value > 0) {
          value++;
      }
      void run() {
          value++;
      }
      """;
    myFixture.configureByText(JShellFileType.INSTANCE, before);
    WriteCommandAction.runWriteCommandAction(getProject(),
                                             () -> CodeStyleManager.getInstance(getProject()).reformat(myFixture.getFile()));
    myFixture.checkResult(after);
  }
}
