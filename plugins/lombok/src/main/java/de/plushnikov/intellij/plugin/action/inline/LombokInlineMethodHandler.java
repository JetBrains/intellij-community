// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.action.inline;

import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.refactoring.inline.JavaInlineActionHandler;
import de.plushnikov.intellij.plugin.psi.LombokLightMethodBuilder;

import static com.intellij.refactoring.inline.InlineMethodHandler.performInline;

/**
 * Custom InlineMethodHandler to support lombok generated methods
 */
public final class LombokInlineMethodHandler extends JavaInlineActionHandler {

  private LombokInlineMethodHandler() {
  }

  @Override
  public boolean canInlineElement(PsiElement element) {
    return element instanceof LombokLightMethodBuilder && element.getLanguage() == JavaLanguage.INSTANCE;
  }

  @Override
  public void inlineElement(final Project project, Editor editor, PsiElement element) {
    performInline(project, editor, (PsiMethod) element, true);
  }
}
