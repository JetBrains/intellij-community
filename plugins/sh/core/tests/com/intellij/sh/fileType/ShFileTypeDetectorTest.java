// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.fileType;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.sh.ShFileType;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiRevalidationTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ShFileTypeDetectorTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testShebangFileDetect1() {
    doTypingTest("#!/usr/bin/env <caret>\n", "zsh", ShFileType.class);
  }
  @Test
  public void testShebangFileDetect2() {
    doTypingTest("#!  /usr/bin/env <caret>\n", "zsh", ShFileType.class);
  }
  @Test
  public void testShebangFileDetect3() {
    doTypingTest("#!/bin/<caret> \n", "bash", ShFileType.class);
  }
  @Test
  public void testShebangFileDetect4() {
    doTypingTest("#! /bin/<caret>   \n", "sh", ShFileType.class);
  }
  @Test
  public void testShebangFileDetect5() {
    doTypingTest("#!/bin/<caret> -x\n", "sh", ShFileType.class);
  }
  @Test
  public void testShebangFileDetect6() {
    doTypingTest("#!C:/AppData/Git/usr/bin/<caret>.exe\n", "sh", ShFileType.class);
  }
  @Test
  public void testInvalidShebangFileDetect1() {
    doTypingTest("#!<caret>\n", " ", PlainTextFileType.class);
  }
  @Test
  public void testInvalidShebangFileDetect2() {
    doTypingTest("/usr/bin<caret>\n", " ", PlainTextFileType.class);
  }

  private void doTypingTest(String initialFileContent, String insertedContent, Class<?> expectedFileType) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("a", initialFileContent);
    myFixture.configureFromExistingVirtualFile(psiFile.getVirtualFile());
    assertTrue(psiFile.getFileType() instanceof PlainTextFileType);
    myFixture.type(insertedContent);
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(myFixture.getProject());
    EdtTestUtil.runInEdtAndWait(() -> {
      FileDocumentManager.getInstance().saveDocument(documentManager.getDocument(psiFile));
      ApplicationManager.getApplication().runWriteAction(() -> {
        FileTypeManagerEx fileTypeManagerEx = (FileTypeManagerEx)FileTypeManager.getInstance();
        fileTypeManagerEx.makeFileTypesChange("sh file type detector test", EmptyRunnable.getInstance());
      });
    });
    PsiRevalidationTestUtil.waitForRevalidation(myFixture.getProject());
    assertTrue(expectedFileType.isInstance(myFixture.getFile().getFileType()));
  }
}
