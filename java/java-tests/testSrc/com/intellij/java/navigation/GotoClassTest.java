// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.navigation;

import com.intellij.codeInsight.navigation.NavigationUtil;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiJavaFile;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.fileEditorManagerFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class GotoClassTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<FileEditorManagerImpl> editorManagerFixture = fileEditorManagerFixture(projectFixture, false);
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath());

  @Test
  public void testGotoClass() {
    PsiJavaFile file = (PsiJavaFile)codeInsightFixture.get().configureByText("Foo.java", """
      public class Foo {
      }

      class Bar {}
      """);

    VirtualFile virtualFile = file.getVirtualFile();
    assertNotNull(virtualFile);
    FileEditorManagerEx manager = FileEditorManagerEx.getInstanceEx(getProject());
    runInEdtAndWait(() -> manager.openFile(virtualFile, true));
    assertEquals(0, getOffset(virtualFile));
    runInEdtAndWait(() -> manager.closeAllFiles());

    PsiClass psiClass = ReadAction.computeBlocking(() -> file.getClasses()[1]);
    int identifierOffset = ReadAction.computeBlocking(() -> psiClass.getNameIdentifier().getTextOffset());
    runInEdtAndWait(() -> NavigationUtil.activateFileWithPsiElement(psiClass));
    assertEquals(identifierOffset, getOffset(virtualFile));

    runInEdtAndWait(() -> getEditor(virtualFile).getCaretModel().moveToOffset(identifierOffset + 3)); // it's still inside the class, so keep it
    assertEquals(identifierOffset + 3, getOffset(virtualFile));
    runInEdtAndWait(() -> manager.closeAllFiles());

    assertThat(runInEdtAndGet(() -> manager.getSelectedEditor())).isNull();
    runInEdtAndWait(() -> NavigationUtil.activateFileWithPsiElement(psiClass));
    assertEquals(identifierOffset + 3, getOffset(virtualFile));

    runInEdtAndWait(() -> {
      getEditor(virtualFile).getCaretModel().moveToOffset(0);
      NavigationUtil.activateFileWithPsiElement(psiClass);
    });
    assertEquals(identifierOffset, getOffset(virtualFile));

    runInEdtAndWait(() -> {
      manager.closeAllFiles();
      NavigationUtil.activateFileWithPsiElement(file); // GoTo file should keep offset
    });
    assertEquals(identifierOffset, getOffset(virtualFile));
  }

  private int getOffset(VirtualFile virtualFile) {
    return runInEdtAndGet(() -> {
      Editor editor = getEditor(virtualFile);
      return editor.getCaretModel().getOffset();
    });
  }

  private Editor getEditor(VirtualFile virtualFile) {
    return ((TextEditor)FileEditorManagerEx.getInstanceEx(getProject()).getSelectedEditor(virtualFile)).getEditor();
  }

  private static Project getProject() {
    return projectFixture.get();
  }
}
