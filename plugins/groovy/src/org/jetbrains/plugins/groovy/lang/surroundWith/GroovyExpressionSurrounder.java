// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.surroundWith;

import com.intellij.lang.surroundWith.PsiUpdateModCommandSurrounder;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression;

public abstract class GroovyExpressionSurrounder extends PsiUpdateModCommandSurrounder {
  protected boolean isApplicable(@NotNull PsiElement element) {
    return element instanceof GrExpression;
  }

  @Override
  public void surroundElements(@NotNull ActionContext context,
                               @NotNull PsiElement @NotNull [] elementsInCopy,
                               @NotNull ModPsiUpdater updater) {
    if (elementsInCopy.length != 1) return;

    PsiElement element = elementsInCopy[0];
    TextRange range = surroundExpression((GrExpression)element, element.getParent());
    if (range != null) updater.select(range);
  }

  protected abstract TextRange surroundExpression(@NotNull GrExpression expression, @Nullable PsiElement context);

  @Override
  public boolean isApplicable(PsiElement @NotNull [] elements) {
    return elements.length == 1 &&  isApplicable(elements[0]);
  }

  protected static void replaceToOldExpression(GrExpression oldExpr, GrExpression replacement) {
    oldExpr.replaceWithExpression(replacement, false);
  }
}
