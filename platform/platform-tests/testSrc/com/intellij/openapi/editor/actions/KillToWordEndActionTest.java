// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.FoldingModel;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.ide.KillRingTransferable;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class KillToWordEndActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testAtWordStart() {
    doTest(
      "this is a <caret>string",
      "this is a <caret>"
    );
  }

  @Test
  public void testInTheMiddle() {
    doTest(
      "th<caret>is is a string",
      "th<caret> is a string"
    );
  }

  @Test
  public void testAtWordEnd() {
    doTest(
      "this is<caret> a string",
      "this is<caret> string"
    );
  }

  @Test
  public void testAtWhiteSpaceBetweenWords() {
    doTest(
      "this  <caret>     is  a string",
      "this  <caret>  a string"
    );
  }

  @Test
  public void testAfterLastWordOnTheLineEnd() {
    doTest(
      "this is the first string<caret>     \n" +
      "this is the second string",
      "this is the first string<caret> is the second string"
    );
  }

  @Test
  public void testAfterLastWord() {
    doTest(
      "this is a string<caret>",
      "this is a string<caret>"
    );
  }

  @Test
  public void testAfterLastWordBeforeWhiteSpace() {
    doTest(
      "this is a string<caret>  ",
      "this is a string<caret>"
    );
  }

  @Test
  public void testAtWhiteSpaceAtLineEnd() {
    doTest(
      "this is the first string  <caret>     \n" +
      "this is the second string",
      "this is the first string  <caret> is the second string"
    );
  }

  @Test
  public void testEscapeChars() {
    codeInsightFixture.get().configureByText(testName + ".java", "class Foo { String s = \"a\\<caret>nb\"; }");
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult("class Foo { String s = \"a\\<caret>b\"; }");
  }

  private void doTest(@NotNull String before, @NotNull String after) {
    codeInsightFixture.get().configureByText(testName + ".txt", before);
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult(after);
  }

  @Test
  public void testSubsequentKillsInterleavedByCaretMove() throws Exception {
    String text = "<caret>first second third";
    codeInsightFixture.get().configureByText(testName + ".txt", text);
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult(" second third");

    runInEdtAndWait(() -> {
      codeInsightFixture.get().getEditor().getCaretModel().moveCaretRelatively(1, 0, false, false, false);
      codeInsightFixture.get().getEditor().getCaretModel().moveCaretRelatively(-1, 0, false, false, false);
    });
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    Object string = getContents();
    assertEquals(" second", string);
  }

  @Test
  public void testSubsequentKills() throws Exception {
    String text = "<caret>first second third";
    codeInsightFixture.get().configureByText(testName + ".txt", text);
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult(" third");

    Object string = getContents();
    assertEquals("first second", string);
  }

  @Test
  public void testBeforeLastWordAtLine() throws Exception {
    codeInsightFixture.get().configureByText(testName + ".txt", "abc <caret>def\nghi");
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult("abc <caret>\nghi");
    assertEquals("def", getContents());
  }

  @Test
  public void testBeforeLastWordAtLineWithTrailingSpace() throws Exception {
    codeInsightFixture.get().configureByText(testName + ".txt", "abc <caret>def \nghi");
    executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
    codeInsightFixture.get().checkResult("abc <caret> \nghi");
    assertEquals("def", getContents());
  }

  @Test
  public void testSubsequentKillsInterruptedBySave() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    final FileDocumentManager manager = FileDocumentManager.getInstance();
    runInEdtAndWait(() -> manager.saveAllDocuments());
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        public Insets getBorderInsets(    }");

    Object string = getContents();
    assertEquals("Component c) {\n        }\n", string);
  }

  @Test
  public void testSubsequentKillsWithFolding() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    final FoldingModel model = codeInsightFixture.get().getEditor().getFoldingModel();
    runInEdtAndWait(() -> model.runBatchFoldingOperation(() -> {
      final FoldRegion foldRegion = model.addFoldRegion(70, 90, "");
      assertNotNull(foldRegion);
      foldRegion.setExpanded(false);
      assertFalse(foldRegion.isExpanded());
    }));

    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    runInEdtAndWait(() -> model.runBatchFoldingOperationDoNotCollapseCaret(() -> {
      final FoldRegion[] regions = model.getAllFoldRegions();
      for (FoldRegion region : regions) {
        assertNotNull(region);
        region.setExpanded(true);
      }

    }));
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        public Insets getBorderInsets(    }");

    Object string = getContents();
    assertEquals("Component c) {\n        }\n", string);
  }

  @Test
  public void testDoubleEditors() throws Exception {
    String text = "<caret>first second third";
    codeInsightFixture.get().configureByText(testName + ".txt", text);
    final Document document = codeInsightFixture.get().getEditor().getDocument();
    EditorFactory editorFactory = EditorFactory.getInstance();
    runInEdtAndWait(() -> {
      Editor otherEditor = editorFactory.createEditor(document, codeInsightFixture.get().getProject());
      try {
        otherEditor.getCaretModel().moveToOffset(document.getTextLength() - 1);
        executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
        executeAction(codeInsightFixture.get(), "EditorKillToWordEnd");
        codeInsightFixture.get().checkResult(" third");

        Object string = getContents();
        assertEquals("first second", string);
      }
      finally {
        editorFactory.releaseEditor(otherEditor);
      }
    });
  }


  @Test
  public void testKillsInterruptedByDelete() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), IdeActions.ACTION_EDITOR_DELETE_LINE);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        }");

    Object string = getContents();
    assertEquals("\n" +
                 "    }", string);
  }

  @Test
  public void testKillsInterruptedByDeleteLine() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), IdeActions.ACTION_EDITOR_DELETE_LINE);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        }");

    Object string = getContents();
    assertEquals("\n" +
                 "    }", string);
  }

  @Test
  public void testKillsInterruptedByDeleteLineEnd() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorDeleteToLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        public Insets getBorderInsets(    }");

    Object string = getContents();
    assertEquals("        }\n", string);
  }

  @Test
  public void testKillsInterruptedByDeleteWord() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorDeleteToWordEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("public class ParentCopy {\n" +
                      "        public Insets getBorderInsets(    }");

    Object string = getContents();
    assertEquals("        }\n", string);
  }

  @Test
  public void testKillsInterruptedBySplit() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorSplitLine");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("""
                        public class ParentCopy {
                                public Insets getBorderInsets(        }
                            }""");

    Object string = getContents();
    assertEquals("""

                                  \s
                   """, string);
  }

  @Test
  public void testKillsInterruptedByStartNewLine() throws Exception {
    String text = """
      public class ParentCopy {
              public Insets getBorderInsets(<caret>Component c) {
              }
          }""";
    codeInsightFixture.get().configureByText(testName + ".java", text);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorStartNewLine");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult("""
                        public class ParentCopy {
                                public Insets getBorderInsets(
                                       \s
                            }""");

    Object string = getContents();
    assertEquals("\n" +
                 "        }", string);
  }

  private static String getContents() throws UnsupportedFlavorException, IOException {
    Transferable contents = CopyPasteManager.getInstance().getContents();
    assertTrue(contents instanceof KillRingTransferable);
    return (String)contents.getTransferData(DataFlavor.stringFlavor);
  }
}
