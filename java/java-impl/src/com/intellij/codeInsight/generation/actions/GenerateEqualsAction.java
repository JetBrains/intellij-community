// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation.actions;

import com.intellij.codeInsight.generation.GenerateEqualsHandler;
import com.intellij.codeInsight.generation.GenerateEqualsHashCodeModCommandAction;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import org.jetbrains.annotations.NotNull;

public class GenerateEqualsAction extends BaseGenerateAction implements DumbAware {
  public GenerateEqualsAction() {
    super(new GenerateEqualsHandler());
  }

  @Override
  public @NotNull ModCommandAction getModCommandAction() {
    return new GenerateEqualsHashCodeModCommandAction();
  }

  @Override
  protected PsiClass getTargetClass(Editor editor, PsiFile file) {
    final PsiClass targetClass = super.getTargetClass(editor, file);
    return targetClass == null || targetClass instanceof PsiAnonymousClass || targetClass instanceof PsiImplicitClass || targetClass.isEnum() ? null : targetClass;
  }
}
