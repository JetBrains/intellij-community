// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.rename;

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.sh.ShTestData;
import com.intellij.sh.backend.rename.ShRenameAllOccurrencesHandler;
import com.intellij.sh.highlighting.ShHighlightUsagesTest;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class ShRenameAllOccurrencesTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(ShTestData.getTestDataPath() + "/rename/");
  }

  @Test
  public void testBasic1() {
    doTest("MY_NAME");
  }

  @Test
  public void testBasic2() {
    doTest(null);
  }

  @Test
  public void testBasic3() {
    doTest("command -v");
  }

  @Test
  public void testSelection1() {
    doTest("Bye");
  }

  @Test
  public void testSelection2() {
    doTest("zsh");
  }

  @Test
  public void testSelection3() {
    doTest("m");
  }

  @Test
  public void testSelection4() {
    doTest("4]]");
  }

  @Test
  public void testNotFunction() {
    doTest("bash");
  }

  @Test
  public void testKeyword1() {
    doTest(null);
  }

  @Test
  public void testKeyword2() {
    doTest(null);
  }

  @Test
  public void testSuppressedRename() {
    ShHighlightUsagesTest.suppressOccurrences(codeInsightFixture.get().getTestRootDisposable());
    doTest(null);
  }

  private void doTest(@Nullable String newName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(myTestName + "-before.sh");
    TemplateManagerImpl.setTemplateTesting(myFixture.getTestRootDisposable());
    boolean renameStarted = EdtTestUtil.runInEdtAndGet(() -> {
      executeRenameAction(newName != null);
      TemplateState templateState = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      if (newName != null) {
        assertNotNull(templateState);
      }
      else {
        assertNull(templateState);
        return false;
      }
      assertFalse(templateState.isFinished());
      myFixture.type(newName);
      templateState.gotoEnd();
      return true;
    });
    if (!renameStarted) {
      return;
    }
    myFixture.checkResultByFile(myTestName + "-after.sh");
    doTestWithPlainTextRenamer(newName);
  }

  private void executeRenameAction(boolean expectEnabled) {
    try {
      executeAction(IdeActions.ACTION_RENAME);
    }
    catch (AssertionError e) {
      if (expectEnabled) {
        throw e;
      }
    }
  }

  private void executeAction(@NotNull String actionId) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Editor editor = myFixture.getEditor();
    Project project = myFixture.getProject();
    CommandProcessor.getInstance()
      .executeCommand(project, () -> EditorTestUtil.executeAction(editor, actionId, true), "", null, editor.getDocument());
    EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(project);
  }

  private void doTestWithPlainTextRenamer(@NotNull String newName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(myTestName + "-before.sh");
    EdtTestUtil.runInEdtAndWait(() -> runWithoutInplaceRename(() -> {
      executeAction(IdeActions.ACTION_RENAME);
      myFixture.getEditor().getUserData(ShRenameAllOccurrencesHandler.RENAMER_KEY).renameTo(newName);
    }));
    myFixture.checkResultByFile(myTestName + "-after.sh");
  }

  static void runWithoutInplaceRename(@NotNull Runnable runnable) {
    Disposable parentDisposable = Disposer.newDisposable();
    ShRenameAllOccurrencesHandler.getMaxInplaceRenameSegmentsRegistryValue().setValue(-1, parentDisposable);
    try {
      runnable.run();
    }
    finally {
      Disposer.dispose(parentDisposable);
    }
  }
}
