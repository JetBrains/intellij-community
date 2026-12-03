// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.resolve;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLResolveTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/resolve/data/";
  }

  @Test
  public void testAnchorsAndAliases() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".yml");
    String answerFilePath = getTestDataPath() + testName + ".resolve.txt";
    String result = ReadAction.computeBlocking(() -> getSerializedResolveResults());
    PlatformTestUtil.assertSameLinesWithFile(answerFilePath, result);
  }

  @NotNull
  private String getSerializedResolveResults() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.getFile();
    List<PsiReference> referenceList = getReferencesInFile(file);
    Editor editor = myFixture.getEditor();
    StringBuilder sb = new StringBuilder();

    for (PsiReference reference : referenceList) {
      PsiElement targetElement = reference.resolve();
      PsiElement sourceElement = reference.getElement();
      TextRange referenceRange = reference.getRangeInElement();
      String sourceElementText = sourceElement.getText();
      int sourceElementOffset = sourceElement.getNode().getStartOffset();
      ASTNode targetElementNode = targetElement.getNode();

      sb
        .append("'")
        .append(referenceRange.subSequence(sourceElementText))
        .append("'")
        .append(" at ")
        .append(editor.offsetToLogicalPosition(referenceRange.getStartOffset() + sourceElementOffset))
        .append(" => ")
        .append('\n')
        .append("  ")
        .append(PsiUtilCore.getElementType(targetElementNode))
        .append(" at ")
        .append(editor.offsetToLogicalPosition(targetElementNode.getStartOffset()))
        .append('\n')
      ;
    }
    return sb.toString();
  }

  @NotNull
  private static List<PsiReference> getReferencesInFile(@NotNull PsiFile file) {
    final List<PsiReference> referencesList = new ArrayList<>();

    file.accept(new PsiElementVisitor() {
      @Override
      public void visitElement(@NotNull PsiElement element) {
        referencesList.addAll(Arrays.asList(element.getReferences()));
        element.acceptChildren(this);
      }
    });

    Collections.sort(referencesList,
                     Comparator.comparingInt(o -> o.getElement().getTextRange().getStartOffset()));

    return referencesList;
  }
}
