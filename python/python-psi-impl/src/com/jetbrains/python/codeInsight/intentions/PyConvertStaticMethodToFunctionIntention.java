// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.intentions;

import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.codeInsight.PyPsiIndexUtil;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

@ApiStatus.Internal
public final class PyConvertStaticMethodToFunctionIntention implements ModCommandAction {
  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("INTN.convert.static.method.to.function");
  }

  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    final PyFunction function = findStaticMethod(context);
    return function != null ? Presentation.of(PyPsiBundle.message("INTN.convert.static.method.to.function")) : null;
  }

  private static @Nullable PyFunction findStaticMethod(@NotNull ActionContext context) {
    if (!(context.file() instanceof PyFile)) {
      return null;
    }
    final PsiElement element = PyUtil.findNonWhitespaceAtOffset(context.file(), context.offset());
    final PyFunction function = PsiTreeUtil.getParentOfType(element, PyFunction.class);
    if (function == null || function.getContainingClass() == null) return null;
    final PyDecoratorList decoratorList = function.getDecoratorList();
    if (decoratorList == null || decoratorList.findDecorator(PyNames.STATICMETHOD) == null) return null;
    return function;
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    final PyFunction function = findStaticMethod(context);
    if (function == null) return ModCommand.nop();
    final List<PsiElement> usages = ContainerUtil.mapNotNull(PyPsiIndexUtil.findUsages(function, false), UsageInfo::getElement);
    return ModCommand.psiUpdate(context, updater -> convert(function, usages, updater));
  }

  private static void convert(@NotNull PyFunction originalFunction, @NotNull List<PsiElement> originalUsages, @NotNull ModPsiUpdater updater) {
    final PyFunction function = updater.getWritable(originalFunction);
    final List<PsiElement> usages = ContainerUtil.map(originalUsages, updater::getWritable);
    final PyClass containingClass = function.getContainingClass();
    if (containingClass == null) return;
    final PyDecoratorList decoratorList = function.getDecoratorList();
    if (decoratorList != null) {
      final PyDecorator decorator = decoratorList.findDecorator(PyNames.STATICMETHOD);
      if (decorator != null) decorator.delete();
    }

    final PsiElement copy = function.copy();
    function.delete();
    containingClass.getContainingFile().addAfter(copy, containingClass);

    for (PsiElement usage : usages) {
      if (usage instanceof PyReferenceExpression referenceExpression && usage.isValid()) {
        PyUtil.removeQualifier(referenceExpression);
      }
    }
  }
}
