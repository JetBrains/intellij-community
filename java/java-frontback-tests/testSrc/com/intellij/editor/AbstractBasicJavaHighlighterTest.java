// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.editor;

import com.intellij.ide.highlighter.HighlighterFactory;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.StringEscapesTokenTypes;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.CheckHighlighterConsistency;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

public abstract class AbstractBasicJavaHighlighterTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  protected EditorHighlighter myHighlighter;
  protected Document myDocument;
  private final ArrayList<Editor> myEditorsToRelease = new ArrayList<>();

  @AfterEach
  void releaseEditors() {
    runInEdtAndWait(() -> {
      for (Editor editor : myEditorsToRelease) {
        EditorFactory.getInstance().releaseEditor(editor);
      }
    });
  }

  protected Project getProject() {
    return projectFixture.get();
  }

  @Test
  public void testEnteringSomeQuotes() {
    Editor editor = initDocument("""
                                   class C {
                                     void foo() {
                                       first();
                                       second();
                                     }
                                   }""");
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      myDocument.insertString(myDocument.getText().lastIndexOf("first"), "'''");
      myDocument.insertString(myDocument.getText().lastIndexOf("second"), " ");
    });
    runInEdtAndWait(() -> CheckHighlighterConsistency.performCheck(editor));
  }

  @Test
  public void testUnicodeEscapeSequence() {
    String prefix = """
      class A {
        String s = ""\"
      """;
    initDocument(prefix +
                 "\\uuuuu005c\\\"\"\";\n" +
                 "}");
    HighlighterIterator iterator = myHighlighter.createIterator(prefix.length());
    assertEquals(StringEscapesTokenTypes.VALID_STRING_ESCAPE_TOKEN, iterator.getTokenType());
    iterator.advance();
    assertEquals(JavaTokenType.TEXT_BLOCK_LITERAL, iterator.getTokenType());
  }

  @Test
  public void testUnicodeBackslashEscapesUnicodeSequence() {
    String prefix = """
      class A {
        String s = ""\"
      """;
    initDocument(prefix +
                 "\\u005c\\u0040\"\"\";\n" +
                 "}");
    HighlighterIterator iterator = myHighlighter.createIterator(prefix.length());
    assertEquals(StringEscapesTokenTypes.VALID_STRING_ESCAPE_TOKEN, iterator.getTokenType());
    iterator.advance();
    assertEquals(JavaTokenType.TEXT_BLOCK_LITERAL, iterator.getTokenType());
  }

  protected Editor initDocument(String text) {
    return runInEdtAndGet(() -> {
      EditorFactory editorFactory = EditorFactory.getInstance();
      myDocument = editorFactory.createDocument(text);
      final Editor editor = editorFactory.createEditor(myDocument, getProject());

      myHighlighter = HighlighterFactory
        .createHighlighter(JavaFileType.INSTANCE, EditorColorsManager.getInstance().getGlobalScheme(), getProject());
      ((EditorEx)editor).setHighlighter(myHighlighter);

      myEditorsToRelease.add(editor);
      return editor;
    });
  }

  /// See IDEA-390719
  @Test
  public void testMarkdownJavadocImproperReset() {
    String input = """
      ///a b
      /// cd
      class Benchmark {}
      """;
    Editor editor = initDocument(input);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      myDocument.insertString(12, " [");
    });
    runInEdtAndWait(() -> CheckHighlighterConsistency.performCheck(editor));
  }

  /// See IDEA-390719
  @Test
  public void testClassicJavadocImproperReset() {
    String input = """
      /**
       * {@snippet :
       *   class H{}
       * }
       *
       * 
       */
      class Benchmark {}
      """;
    Editor editor = initDocument(input);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      myDocument.insertString(45, """
        {@snippet :
          {{{{
         }
        """);
    });
    runInEdtAndWait(() -> CheckHighlighterConsistency.performCheck(editor));
  }
}
