// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.scratch;

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.lang.xml.XMLLanguage;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.fileTypes.StdFileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ScratchFileTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();

  private PsiFile createXmlScratch(String text) {
    ScratchFileCreationHelper.Context context = new ScratchFileCreationHelper.Context();
    context.language = XMLLanguage.INSTANCE;
    context.text = text;
    context.caretOffset = text.length();
    return ScratchFileCreator.doCreateNewScratch(projectFixture.get(), context);
  }

  @Test
  public void testXmlCompletion() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = createXmlScratch("<");
      EditorOpenTestUtil.awaitPendingEditorOpen(projectFixture.get());
      Editor editor = FileEditorManager.getInstance(projectFixture.get()).getSelectedTextEditor();
      assertNotNull(editor);
      assertSame(file.getVirtualFile(), FileDocumentManager.getInstance().getFile(editor.getDocument()));
      assertEquals(1, editor.getCaretModel().getOffset());
      new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(projectFixture.get(), editor);
    });
  }

  @Test
  public void testIsFileOfTypeWorks() {
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteAction.run(() -> {
        assertTrue(FileTypeManager.getInstance().isFileOfType(createXmlScratch("").getVirtualFile(), StdFileTypes.XML));
      });
      EditorOpenTestUtil.awaitPendingEditorOpen(projectFixture.get());
    });
  }

  @Test
  public void testCreateScratchOrTempFileReturnsScratch() {
    VirtualFile file = ScratchFileCreator.createScratchOrTempFile(projectFixture.get(), "report.txt", PlainTextLanguage.INSTANCE, "text");
    assertNotNull(file);
    assertTrue(ScratchUtil.isInScratchesRoot(file));
  }
}
