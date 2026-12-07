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
import com.jetbrains.python.psi.PyTryExceptStatement;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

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
      checkLazyModulesImport(node);
    }

    @Override
    public void visitPyFromImportStatement(@NotNull PyFromImportStatement node) {
      checkLazyModulesImport(node);
    }

    private void checkLazyModulesImport(@NotNull PyImportStatementBase node) {
      if (node.isLazy() || !node.isEffectivelyLazy()) return;
      if (PsiTreeUtil.getParentOfType(node, FORBIDDEN_LAZY_IMPORT_CONTAINERS) != null ||
          node instanceof PyFromImportStatement from && from.isStarImport()) {
        registerProblem(node, PyPsiBundle.message("INSP.lazy.import.will.be.evaluated.eagerly"),
                        ProblemHighlightType.GENERIC_ERROR_OR_WARNING);
      }
    }
  }
}
