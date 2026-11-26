// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.PsiUpdateModCommandQuickFix;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyParameterList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * User: ktisha
 * <p>
 * QuickFix to add parameter to unresolved reference
 */
@ApiStatus.Internal
public class UnresolvedReferenceAddParameterQuickFix extends PsiUpdateModCommandQuickFix {
  private final String myName;

  public UnresolvedReferenceAddParameterQuickFix(String name) {
    myName = name;
  }

  @Override
  public @NotNull String getName() {
    return PyPsiBundle.message("QFIX.unresolved.reference.add.param", myName);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.NAME.unresolved.reference.add.param");
  }

  @Override
  protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
    final PyFunction function = PsiTreeUtil.getParentOfType(element, PyFunction.class);
    if (function == null) return;
    final String name = element.getText();
    final PyElementGenerator elementGenerator = PyElementGenerator.getInstance(project);
    final PyParameterList parameterList = function.getParameterList();
    parameterList.addParameter(elementGenerator.createParameter(name + "=None"));
    final PyNamedParameter parameter = parameterList.findParameterByName(name);
    final PyExpression defaultValue = parameter != null ? parameter.getDefaultValue() : null;
    if (defaultValue != null) {
      updater.templateBuilder().field(defaultValue, defaultValue.getText());
    }
  }
}
