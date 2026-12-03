// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.navigation;

import com.intellij.ide.actions.CopyReferenceAction;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.yaml.psi.YAMLFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
public class YAMLCopyReferenceTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/navigation/data/";
  }

  @Test
  public void testSimpleConfig() {
    doTest("top.next.targetKey");
  }

  @Test
  public void testArrayInPath() {
    doTest("top.next.list[1].targetKey");
  }

  @Test
  public void testExplicitKey() {
    doTest("top.next.several line targetKey");
  }

  @Test
  public void testPlainTextValue() {
    checkEmptyReference();
  }

  @Test
  public void testComment() {
    checkEmptyReference();
  }

  @Test
  public void testFileNoReference() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("simpleConfig.yml");
    String qualifiedName = ReadAction.computeBlocking(() -> {
      PsiElement element = myFixture.getElementAtCaret();
      PsiFile file = element.getContainingFile();
      assertInstanceOf(YAMLFile.class, file);
      return CopyReferenceAction.elementToFqn(file);
    });
    assertEquals("simpleConfig.yml", qualifiedName);
  }

  private void checkEmptyReference() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String reference = configureAndCopyReference();
    int line = ReadAction.computeBlocking(() -> myFixture.getEditor().getDocument().getLineNumber(myFixture.getCaretOffset()));
    String expected = PlatformTestUtil.getTestName(testMethodName, true) + ".yml:" + (line + 1);
    assertEquals(expected, reference);
  }

  private void doTest(String result) {
    String reference = configureAndCopyReference();
    assertEquals(result, reference);
  }

  @NotNull
  private String configureAndCopyReference() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.performEditorAction(IdeActions.ACTION_COPY_REFERENCE);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    });
    String reference;
    try {
      reference = (String)CopyPasteManager.getInstance().getContents().getTransferData(DataFlavor.stringFlavor);
    }
    catch (UnsupportedFlavorException | IOException e) {
      throw new RuntimeException(e);
    }
    return reference;
  }
}
