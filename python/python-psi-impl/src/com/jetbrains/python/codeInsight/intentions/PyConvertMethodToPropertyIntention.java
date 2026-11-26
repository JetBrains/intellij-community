// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.intentions;

import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.codeInsight.PyPsiIndexUtil;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyRecursiveElementVisitor;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyReturnStatement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PyYieldExpression;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

@ApiStatus.Internal
public final class PyConvertMethodToPropertyIntention implements ModCommandAction {
  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("INTN.convert.method.to.property");
  }

  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    return findMethod(context) != null ? Presentation.of(PyPsiBundle.message("INTN.convert.method.to.property")) : null;
  }

  private static @Nullable PyFunction findMethod(@NotNull ActionContext context) {
    if (!(context.file() instanceof PyFile)) {
      return null;
    }
    final PsiElement element = PyUtil.findNonWhitespaceAtOffset(context.file(), context.offset());
    final PyFunction function = PsiTreeUtil.getParentOfType(element, PyFunction.class);
    if (function == null) return null;
    final PyClass containingClass = function.getContainingClass();
    if (containingClass == null) return null;
    if (function.getParameterList().getParameters().length > 1) return null;

    final PyDecoratorList decoratorList = function.getDecoratorList();
    if (decoratorList != null) return null;

    final boolean[] available = {false};
    function.accept(new PyRecursiveElementVisitor() {
      @Override
      public void visitPyReturnStatement(@NotNull PyReturnStatement node) {
        if (node.getExpression() != null)
          available[0] = true;
      }

      @Override
      public void visitPyYieldExpression(@NotNull PyYieldExpression node) {
        available[0] = true;
      }
    });

    return available[0] ? function : null;
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    final PyFunction function = findMethod(context);
    if (function == null) return ModCommand.nop();
    final List<PsiElement> usages = ContainerUtil.mapNotNull(PyPsiIndexUtil.findUsages(function, false), UsageInfo::getElement);
    return ModCommand.psiUpdate(context, updater -> convert(function, usages, updater));
  }

  private static void convert(@NotNull PyFunction originalFunction, @NotNull List<PsiElement> originalUsages, @NotNull ModPsiUpdater updater) {
    final PyFunction function = updater.getWritable(originalFunction);
    final List<PsiElement> usages = ContainerUtil.map(originalUsages, updater::getWritable);
    PyUtil.addDecorator(function, "@" + PyNames.PROPERTY);
    deleteUsages(usages);
  }

  private static void deleteUsages(@NotNull List<PsiElement> usages) {
    for (PsiElement usageElement : usages) {
      if (usageElement instanceof PyReferenceExpression) {
        final PsiElement parent = usageElement.getParent();
        if (parent instanceof PyCallExpression callExpression) {
          convertCallExpToRefExpr(callExpression);
        }
      }
    }
  }

  private static void convertCallExpToRefExpr(PyCallExpression callExpression) {
    PyExpression callee = callExpression.getCallee();
    if (callee == null) {
      throw new PsiInvalidElementAccessException(callExpression);
    }

    String newReferenceExpressionText = callee.getText();

    PyExpression newExpression = PyElementGenerator.getInstance(callExpression.getProject())
      .createExpressionFromText(LanguageLevel.forElement(callExpression), newReferenceExpressionText);

    if (newExpression instanceof PyReferenceExpression referenceExpression) {
      callExpression.replace(referenceExpression);
    }
    else {
      throw new IllegalStateException(
        "Failed to create reference expression from call expression with text: \"" + callExpression.getText() + "\"");
    }
  }
}
