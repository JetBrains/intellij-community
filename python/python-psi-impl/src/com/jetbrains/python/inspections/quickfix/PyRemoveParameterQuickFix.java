// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.codeInsight.PyPsiIndexUtil;
import com.jetbrains.python.documentation.docstrings.PyDocstringGenerator;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableParameterImpl;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

@ApiStatus.Internal
public class PyRemoveParameterQuickFix extends ModCommandQuickFix {

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.NAME.remove.parameter");
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    final PyParameter psi = PyUtil.as(descriptor.getPsiElement(), PyParameter.class);
    assert psi != null;
    final PyFunction function = PsiTreeUtil.getParentOfType(psi, PyFunction.class);
    if (function == null) {
      return ModCommand.psiUpdate(psi, PsiElement::delete);
    }

    final PyCallableParameter parameter = PyCallableParameterImpl.psi(psi);
    final var parameterName = parameter.getName();
    final var context = TypeEvalContext.codeAnalysis(project, psi.getContainingFile());
    final var resolveContext = PyResolveContext.defaultContext(context);

    final var arguments = StreamEx
      .of(PyPsiIndexUtil.findUsages(function, true))
      .map(UsageInfo::getElement)
      .nonNull()
      .map(PsiElement::getParent)
      .select(PyCallExpression.class)
      .flatCollection(callExpression -> callExpression.multiMapArguments(resolveContext))
      .flatCollection(mapping -> mapping.getMappedParameters().entrySet())
      .filter(entry -> parameter.equals(entry.getValue()))
      .map(Map.Entry::getKey)
      .toList();

    final var updateDocstring = function.getDocStringExpression() != null && parameterName != null;

    final List<PyParameter> overloadParameters = parameterName == null ? List.of() : StreamEx
      .of(PyiUtil.getOverloads(function, context))
      .map(overload -> ContainerUtil.find(overload.getParameterList().getParameters(),
                                          overloadParameter -> parameterName.equals(overloadParameter.getName())))
      .nonNull()
      .toList();

    return ModCommand.psiUpdate(ActionContext.from(descriptor), updater -> {
      final var writableArguments = ContainerUtil.map(arguments, updater::getWritable);
      final var writableOverloadParameters = ContainerUtil.map(overloadParameters, updater::getWritable);
      final var writableFunction = updater.getWritable(function);
      final var writableParameter = updater.getWritable(psi);

      writableArguments.forEach(PsiElement::delete);
      if (updateDocstring) {
        PyDocstringGenerator.forDocStringOwner(writableFunction).withoutParam(parameterName).buildAndInsert();
      }
      writableOverloadParameters.forEach(PsiElement::delete);
      writableParameter.delete();
    });
  }
}
