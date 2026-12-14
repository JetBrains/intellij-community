// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.formatter.java;

import com.intellij.ide.highlighter.JShellFileType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.java.psi.formatter.java.JavaFormatterFixtureKt.javaFormatterFixture;
import static com.intellij.java.psi.formatter.java.JavaFormatterFixtureKt.javaFormatterProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class JShellFormatterTest {
  private static final TestFixture<LightJavaProject> projectFixture = javaFormatterProjectFixture();
  private final TestFixture<JavaFormatterFixture> formatterFixture = javaFormatterFixture(projectFixture);

  @Test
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
    doTextTest(before, after);
  }

  @Test
  public void testTopLevelSnippetIndentationAfterImportList() {
    String before = """
      import java.util.Arrays;

          String[] testArr1 = new String[]{"a", "b", "c"};
          String[] testArr2 = new String[]{"a", "e", "f"};

          Arrays.stream(testArr1)
      """;
    String after = """
      import java.util.Arrays;

      String[] testArr1 = new String[]{"a", "b", "c"};
      String[] testArr2 = new String[]{"a", "e", "f"};

      Arrays.stream(testArr1)
      """;
    doTextTest(before, after);
  }

  private void doTextTest(String before, String after) {
    JavaFormatterFixture formatter = formatterFixture.get();
    PsiFile file = formatter.createFile("A." + JShellFileType.DEFAULT_EXTENSION, before);
    WriteCommandAction.runWriteCommandAction(formatter.getProject(), () -> {
      CodeStyleManager.getInstance(formatter.getProject()).reformat(file);
    });
    assertEquals(after, ReadAction.computeBlocking(() -> file.getText()));
  }
}
