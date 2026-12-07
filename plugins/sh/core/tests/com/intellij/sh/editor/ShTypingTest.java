// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.editor;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class ShTypingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  // @formatter:off
  @Test public void testString()              { doTypingTest("<caret>", "\"", "\"<caret>\"");         }
  @Test public void testRawString()           { doTypingTest("<caret>", "'", "'<caret>'");            }
  @Test public void testBackQuote()           { doTypingTest("<caret>", "`", "`<caret>`");            }

  @Test public void testStringBeforeFoo()     { doTypingTest("<caret>foo", "\"", "\"<caret>foo");     }
  @Test public void testRawStringBeforeFoo()  { doTypingTest("<caret>foo", "'", "'<caret>foo");       }
  @Test public void testBackQuoteBeforeFoo()  { doTypingTest("<caret>foo", "`", "`<caret>foo");       }

  @Test public void testQuoteAfterFoo()      { doTypingTest("\"foo<caret>", "\"", "\"foo\"<caret>");   }
  @Test public void testRawStringAfterFoo()  { doTypingTest("'foo<caret>", "'", "'foo'<caret>");       }
  @Test public void testBackQuoteAfterFoo()  { doTypingTest("`foo<caret>", "`", "`foo`<caret>");       }

  @Test public void testStringAfter()         { doTypingTest("\"<caret>\"", "\"", "\"\"<caret>");     }
  @Test public void testRawStringAfter()      { doTypingTest("'<caret>'", "'", "''<caret>");          }
  @Test public void testBackQuoteAfter()      { doTypingTest("`<caret>`", "`", "``<caret>");          }

  @Test public void testStringBackspace()     { doBackspaceTest("\"<caret>\"", "<caret>");            }
  @Test public void testRawStringBackspace()  { doBackspaceTest("'<caret>'", "<caret>");              }
  @Test public void testQuoteBackspace()      { doBackspaceTest("`<caret>`", "<caret>");              }
  // @formatter:on

  private void doTypingTest(String before, String forType, String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", before);
    myFixture.type(forType);
    myFixture.checkResult(after);
  }

  private void doBackspaceTest(String before, String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", before);
    Editor editor = myFixture.getEditor();
    Project project = myFixture.getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(
        project, () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_BACKSPACE, true), "", null, editor.getDocument());
      EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(project);
    });
    myFixture.checkResult(after);
  }
}
