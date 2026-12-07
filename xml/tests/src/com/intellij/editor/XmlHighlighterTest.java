// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.editor;

import com.intellij.ide.highlighter.XHtmlFileType;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory;
import com.intellij.openapi.project.Project;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.xml.XmlTokenType;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.CheckHighlighterConsistency;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class XmlHighlighterTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private Document doc;
  private EditorEx editor;
  private EditorHighlighter highlighter;
  private int offset;

  private void configure(String s1, String s2, FileType fileType) {
    offset = s1.length();
    doc = new DocumentImpl(s1 + s2);
    editor = (EditorEx)EditorFactory.getInstance().createEditor(doc);
    SyntaxHighlighter syntaxHighlighter = SyntaxHighlighterFactory.getSyntaxHighlighter(fileType, null, null);
    assert syntaxHighlighter != null;
    highlighter = new LexerEditorHighlighter(syntaxHighlighter, EditorColorsManager.getInstance().getGlobalScheme());
    editor.setHighlighter(highlighter);
  }

  @AfterEach
  void tearDown() {
    if (editor != null) {
      EdtTestUtil.runInEdtAndWait(() -> EditorFactory.getInstance().releaseEditor(editor));
      editor = null;
    }
  }

  @Test
  public void testRecoveryAfterAttributeModification() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("<root><tag attr=\"", "value\"/></root>", XmlFileType.INSTANCE);

      runTest(() -> {
        doc.insertString(offset, "q");
        doc.insertString(offset + 1, "q");
      });
    });
  }

  @Test
  public void testRecoveryInXHTML() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("""
                  <html:form action="/arquivo/associar">
                    <html:hidden property="idAcao"/>
                    """, "<html:hidden property=\"possuiMensagem\"/>\n" +
                         "</html:form>", XHtmlFileType.INSTANCE);

      runTest(() -> doc.insertString(offset, "\n"));
    });
  }

  @Test
  public void testWrappedWithEL() {
    EdtTestUtil.runInEdtAndWait(() -> {
      // Found by XmlCodeInsightSanityTest.testIncrementalHighlighterUpdate
      configure("<idea-plugin><name>Remote", " Interpreter</name></idea-plugin>", XmlFileType.INSTANCE);

      runConsistencyTest( () -> {
        // Wrapping ' Interpreter'. Note space in front
        doc.insertString(offset, "${");
        doc.insertString(offset + 14, "}");
      });
    });
  }

  @Test
  public void testUnfinishedStringInDoctype() {
    EdtTestUtil.runInEdtAndWait(() -> {
      // Found by XmlCodeInsightSanityTest.testIncrementalHighlighterUpdate
      //noinspection TextBlockMigration
      configure("<!DOCTYPE faces-config PUBLIC\n" +
                "  \"-//Sun Microsystems, Inc.//DTD JavaServer Faces Config 1.0//EN",
                "\"\n" +
                "  \"http://java.sun.com/dtd/web-facesconfig_1_1.dtd\">\n" +
                "<faces-config>\n" +
                "</faces-config>\n", XmlFileType.INSTANCE);

      runConsistencyTest( () -> {
        doc.deleteString(offset, doc.getTextLength()); // Remove everything after 'EN', leave string unfinished
        doc.insertString(offset - 25, "\""); // Close string in the middle
      });
    });
  }

  @Test
  public void testUnclosedCommentAtEnd() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("<a></a>\n<!--", "", XHtmlFileType.INSTANCE);

      CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> ApplicationManager.getApplication().runWriteAction(() -> doc.insertString(offset, " -")), "", null);
      List<IElementType> newTokens = EditorTestUtil.getAllTokens(highlighter);
      assertSame(XmlTokenType.XML_BAD_CHARACTER, newTokens.get(newTokens.size() - 1), "Detecting wrong char in comment data");
    });
  }

  private void runTest(Runnable action) {
    List<IElementType> oldTokens = EditorTestUtil.getAllTokens(highlighter);
    CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> ApplicationManager.getApplication().runWriteAction(action), "", null);
    List<IElementType> newTokens = EditorTestUtil.getAllTokens(highlighter);
    assertEquals(oldTokens, newTokens);
  }

  private void runConsistencyTest(Runnable action) {
    CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> ApplicationManager.getApplication().runWriteAction(action), "", null);
    CheckHighlighterConsistency.performCheck(editor);
  }
}
