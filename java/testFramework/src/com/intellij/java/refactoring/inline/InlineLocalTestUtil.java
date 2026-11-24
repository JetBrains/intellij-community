// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring.inline;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.refactoring.inline.InlineLocalHandler;
import com.intellij.testFramework.PlatformTestUtil;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

public final class InlineLocalTestUtil {
  private static PsiLocalVariable getTarget(Editor editor) {
    PsiElement element = TargetElementUtil
      .findTargetElement(editor, TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);
    assertInstanceOf(PsiLocalVariable.class, element);

    return (PsiLocalVariable)element;
  }

  public static void performInline(Project project, Editor editor) {
    PsiLocalVariable element = getTarget(editor);
    new InlineLocalHandler().inlineElement(project, editor, element);
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
  }
}
