// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Key;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.TreeUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The postponed formatting of a file copy with forced postponed formatting, like the copy of {@code ModCommand.psiUpdate},
 * looks for the nodes with a mark to reformat.
 */
@TestApplication
public class ReformatMarksOfFileCopyTest {
  private static final Key<Boolean> OTHER_DATA = Key.create("ReformatMarksOfFileCopyTest.other");
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  /** A code block that is not parsed has no node with a mark, so the pass must not parse it. */
  @Test
  public void pass_does_not_parse_a_code_block() {
    String text = "class A { void  foo( ) { int x = 1; } }";
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    PsiJavaFile file = (PsiJavaFile)fixture.addFileToProject("A.java", text);
    ReadAction.runBlocking(() -> {
      PsiJavaFile copy = (PsiJavaFile)file.copy();
      PostprocessReformattingAspect.getInstance(copy.getProject()).forcePostprocessFormat(copy, fixture.getTestRootDisposable());
      format(copy);
      assertEquals(text, copy.getText());

      PsiMethod method = copy.getClasses()[0].getMethods()[0];
      ASTNode body = Objects.requireNonNull(method.getBody()).getNode();
      assertTrue(TreeUtil.isCollapsedChameleon(body));

      CodeEditUtil.markToReformat(method.getNode(), true);
      format(copy);
      assertFalse(CodeEditUtil.isMarkedToReformat(method.getNode()));
      assertNotEquals(text, copy.getText());
    });
  }

  /** A pass handles a mark of each kind, also on a node that has other user data. A node with no mark keeps its text. */
  @Test
  public void pass_handles_a_mark_of_each_kind() {
    String text = "class A { int  a; int  b;   int  c; }";
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    PsiJavaFile file = (PsiJavaFile)fixture.addFileToProject("B.java", text);
    ReadAction.runBlocking(() -> {
      PsiJavaFile copy = (PsiJavaFile)file.copy();
      PostprocessReformattingAspect.getInstance(copy.getProject()).forcePostprocessFormat(copy, fixture.getTestRootDisposable());
      for (PsiField field : fields(copy)) {
        field.getNode().putUserData(OTHER_DATA, true);
      }
      format(copy);
      assertEquals(text, copy.getText());

      ASTNode marked = fields(copy)[1].getNode();
      CodeEditUtil.markToReformat(marked, true);
      format(copy);
      assertFalse(CodeEditUtil.isMarkedToReformat(marked));
      assertEquals("class A { int  a;\n    int b;   int  c; }", copy.getText());

      TreeElement markedBefore = (TreeElement)fields(copy)[2].getNode();
      CodeEditUtil.markToReformatBefore(markedBefore, true);
      format(copy);
      assertFalse(CodeEditUtil.isMarkedToReformatBefore(markedBefore));
      assertEquals("class A { int  a;\n    int b;\n    int  c; }", copy.getText());
    });
  }

  private static PsiField[] fields(PsiJavaFile copy) {
    return copy.getClasses()[0].getFields();
  }

  private static void format(PsiJavaFile copy) {
    FileViewProvider viewProvider = copy.getViewProvider();
    PostprocessReformattingAspect.getInstance(copy.getProject()).doPostponedFormatting(viewProvider);
  }
}
