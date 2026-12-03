// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi;

import com.intellij.codeInsight.daemon.impl.TestDaemonCodeAnalyzerImpl;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.impl.DocumentCommitThread;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.TreeDepthMarkCheck;
import com.intellij.psi.impl.source.tree.LazyParseableElement;
import com.intellij.psi.text.BlockSupport;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ref.GCWatcher;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the lifetime of {@link BlockSupport#TREE_DEPTH_LIMIT_EXCEEDED} on a Java file.
 * A method body is a collapsed chameleon in the parse of the file, so the parse of the file does not see its depth.
 * While the file has the mark, each commit replaces the whole file and makes each PSI element of the file invalid.
 * {@link TreeDepthMarkCheck} clears the mark after a commit if no part of the file is deep.
 */
@TestApplication
public class JavaTreeDepthLimitTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> fixture = lightJavaCodeInsightFixture(projectFixture);

  private static final int DEPTH = BlockSupport.INCREMENTAL_REPARSE_DEPTH_LIMIT + 10;
  private static final String DEEP_EXPRESSION = "(".repeat(DEPTH) + "1" + ")".repeat(DEPTH);

  @Test
  public void fileWithoutItsDeepExpressionLosesTheDepthMark() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("class A { int f = 1; void m() { int x = " + DEEP_EXPRESSION + "; } }");
      Document document = fixture.get().getEditor().getDocument();
      int deepStart = document.getText().indexOf("((");
      change(() -> document.replaceString(deepStart, deepStart + DEEP_EXPRESSION.length(), "2"));
      waitForScheduledChecks();
      assertFalse(BlockSupport.isTooDeep(fixture.get().getFile()), "the depth mark of the shallow file");

      PsiElement fieldF = fixture.get().getFile().findElementAt(document.getText().indexOf("f ="));
      assertNotNull(fieldF);
      change(() -> document.insertString(document.getText().indexOf("2"), "3"));
      assertTrue(fieldF.isValid(), "the field outside of the changed method");
    });
  }

  @Test
  public void fileWithItsDeepExpressionKeepsTheDepthMark() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("class A { int f = 1; void m() { int x = " + DEEP_EXPRESSION + "; } void n() { int y = 2; } }");
      Document document = fixture.get().getEditor().getDocument();
      change(() -> document.insertString(document.getText().indexOf("2;"), "3"));
      waitForScheduledChecks();
      assertTrue(BlockSupport.isTooDeep(fixture.get().getFile()), "the depth mark of the deep file");
    });
  }

  @Test
  public void checkKeepsTheMethodBodiesCollapsed() {
    EdtTestUtil.runInEdtAndWait(() -> {
      configure("class A { void m() { int x = " + DEEP_EXPRESSION + "; } void n() { int y = 2; } }");
      Document document = fixture.get().getEditor().getDocument();
      int deepStart = document.getText().indexOf("((");
      change(() -> document.replaceString(deepStart, deepStart + DEEP_EXPRESSION.length(), "1"));
      waitForScheduledChecks();
      assertFalse(BlockSupport.isTooDeep(fixture.get().getFile()), "the depth mark of the shallow file");

      PsiClass aClass = ((PsiJavaFile)fixture.get().getFile()).getClasses()[0];
      for (PsiMethod method : aClass.getMethods()) {
        PsiCodeBlock body = method.getBody();
        assertNotNull(body);
        assertFalse(((LazyParseableElement)body.getNode()).isParsed(), "the parse of the body of " + method.getName());
      }
    });
  }

  @Test
  public void checkHoldsNoFile() {
    EdtTestUtil.runInEdtAndWait(() -> {
      GCWatcher watcher = createRegisteredFile();
      // The daemon handles the change of the file in the background: its flush iterates the file status map with the document of the file,
      // so it holds the file until the flush ends.
      new TestDaemonCodeAnalyzerImpl(fixture.get().getProject()).waitForUpdateFileStatusBackgroundQueueInTests();
      watcher.ensureCollected();
      assertEquals(0, getCheck().registeredFileCount(), "the registered files after the collection of the file");
    });
  }

  /** Creates a deep file that is not in the project, and commits a change of it, so the check registers the file. */
  private GCWatcher createRegisteredFile() {
    waitForScheduledChecks();
    Project project = fixture.get().getProject();
    String text = "class B { void m() { int x = " + DEEP_EXPRESSION + "; } }";
    PsiFile file = PsiFileFactory.getInstance(project)
      .createFileFromText("B.java", JavaFileType.INSTANCE, text, System.currentTimeMillis(), true);
    assertNotNull(file.findElementAt(text.indexOf("((")), "the leaf in the deep method body");
    assertTrue(BlockSupport.isTooDeep(file), "the depth mark after the parse of the deep method body");

    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
    Document document = documentManager.getDocument(file);
    assertNotNull(document);
    // The undo manager holds the file of an undoable change.
    UndoUtil.disableUndoFor(document);
    // A background commit of the change holds the file until its commit job ends.
    ((PsiDocumentManagerEx)documentManager).disableBackgroundCommit(fixture.get().getTestRootDisposable());
    WriteCommandAction.runWriteCommandAction(project, () -> document.insertString(0, " "));
    documentManager.commitDocument(document);
    assertEquals(1, getCheck().registeredFileCount(), "the registered files after the commit");
    return GCWatcher.tracking(file);
  }

  /** Configures the file and parses the deep method body, so the file gets the mark. */
  private void configure(String text) {
    fixture.get().configureByText("A.java", text);
    assertNotNull(fixture.get().getFile().findElementAt(text.indexOf("((")), "the leaf in the deep method body");
    assertTrue(BlockSupport.isTooDeep(fixture.get().getFile()), "the depth mark after the parse of the deep method body");
  }

  private void change(Runnable action) {
    WriteCommandAction.runWriteCommandAction(fixture.get().getProject(), action);
    PsiDocumentManager.getInstance(fixture.get().getProject()).commitDocument(fixture.get().getEditor().getDocument());
  }

  private void waitForScheduledChecks() {
    getCheck().waitForScheduledChecks(30, TimeUnit.SECONDS);
  }

  private TreeDepthMarkCheck getCheck() {
    return fixture.get().getProject().getService(DocumentCommitThread.PerProjectDocumentCommitRegistry.class).getTreeDepthMarkCheck();
  }
}
