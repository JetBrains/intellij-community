// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.validation;

import com.intellij.psi.PsiElement;
import com.jetbrains.python.ast.impl.PyUtilCore;
import com.jetbrains.python.highlighting.PyHighlighter;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Marks built-in names.
 */
@ApiStatus.Internal
public class PyBuiltinHighlightingAnnotator extends PyAnnotatorBase {

  @Override
  public boolean runInBatchMode() {
    return false;
  }

  @Override
  protected void annotate(@NotNull PsiElement element, @NotNull PyAnnotationHolder holder) {
    if (holder.isBatchMode()) return;
    element.accept(new MyVisitor(holder));
  }

  private static class MyVisitor extends PyElementVisitor {
    private final @NotNull PyAnnotationHolder myHolder;

    private MyVisitor(@NotNull PyAnnotationHolder holder) { myHolder = holder; }

    @Override
    public void visitPyReferenceExpression(@NotNull PyReferenceExpression node) {
      if (node.getName() == null || PyUtilCore.isDunderAttribute(node)) return;
      if ((PyBuiltinCache.isInBuiltins(node) || PyUtil.isPy2ReservedWord(node)) && !(node.getParent() instanceof PyDecorator)) {
        myHolder.addHighlightingAnnotation(node, PyHighlighter.PY_BUILTIN_NAME);
      }
    }
  }
}