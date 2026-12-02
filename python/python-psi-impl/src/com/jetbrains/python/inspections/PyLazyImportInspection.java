// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.codeInspection.LocalInspectionToolSession;
import com.intellij.codeInspection.ProblemHighlightType;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyImportStatement;
import com.jetbrains.python.psi.PyImportStatementBase;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyTryExceptStatement;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Reports invalid placement of {@code lazy} imports (PEP 810):
 * <ul>
 *   <li>inside a function, class, or any part of a {@code try} statement</li>
 *   <li>{@code lazy from ... import *}</li>
 *   <li>{@code lazy from __future__ import ...}</li>
 * </ul>
 */
@ApiStatus.Internal
public final class PyLazyImportInspection extends PyInspection {

  /**
   * PSI containers in which a {@code lazy} import (PEP 810) is forbidden: anything but the module level.
   */
  @SuppressWarnings("unchecked")
  public static final Class<? extends PsiElement>[] FORBIDDEN_LAZY_IMPORT_CONTAINERS = new Class[] {
    PyFunction.class, PyClass.class, PyTryExceptStatement.class
  };

  @Override
  public @NotNull PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder,
                                                 boolean isOnTheFly,
                                                 @NotNull LocalInspectionToolSession session) {
    return new Visitor(holder, PyInspectionVisitor.getContext(session));
  }

  private static final class Visitor extends PyInspectionVisitor {
    Visitor(@Nullable ProblemsHolder holder, @NotNull TypeEvalContext context) {
      super(holder, context);
    }

    @Override
    public void visitPyImportStatement(@NotNull PyImportStatement node) {
      if (!node.isEffectivelyLazy()) return;
      checkPlacement(node, node.isLazy());
    }

    @Override
    public void visitPyFromImportStatement(@NotNull PyFromImportStatement node) {
      if (!node.isEffectivelyLazy()) return;
      boolean keyword = node.isLazy();
      if (node.isStarImport()) {
        String key = keyword ? "INSP.lazy.import.cannot.be.star.import" : "INSP.lazy.import.should.not.be.star.import";
        ProblemHighlightType highlight = keyword ? ProblemHighlightType.GENERIC_ERROR : ProblemHighlightType.GENERIC_ERROR_OR_WARNING;
        registerProblem(anchor(node), PyPsiBundle.message(key), highlight);
        return;
      }
      if (node.isFromFuture()) {
        registerProblem(anchor(node), PyPsiBundle.message("INSP.lazy.import.cannot.import.from.future"),
                        ProblemHighlightType.GENERIC_ERROR);
        return;
      }
      checkPlacement(node, keyword);
    }

    private void checkPlacement(@NotNull PyImportStatementBase node, boolean keyword) {
      if (PsiTreeUtil.getParentOfType(node, FORBIDDEN_LAZY_IMPORT_CONTAINERS) != null) {
        String key = keyword ? "INSP.lazy.import.must.appear.at.module.level" : "INSP.lazy.import.should.appear.at.module.level";
        ProblemHighlightType highlight = keyword ? ProblemHighlightType.GENERIC_ERROR : ProblemHighlightType.GENERIC_ERROR_OR_WARNING;
        registerProblem(anchor(node), PyPsiBundle.message(key), highlight);
      }
    }

    private static @NotNull PsiElement anchor(@NotNull PyStatement node) {
      PsiElement first = node.getFirstChild();
      return first != null ? first : node;
    }
  }
}
