// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ig.fixes;

import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService;
import com.siyeh.InspectionGadgetsBundle;
import org.jetbrains.annotations.NotNull;

/**
 * @author Bas Leijdekkers
 */
public class IntroduceVariableFix extends ModCommandQuickFix {

  private final boolean myOnQualifier;

  public IntroduceVariableFix(boolean onQualifier) {
    myOnQualifier = onQualifier;
  }

  @Override
  public @NotNull String getFamilyName() {
    return InspectionGadgetsBundle.message("introduce.variable.quickfix");
  }

  @Override
  public boolean availableInBatchMode() {
    return false;
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    JavaIntroduceVariableModCommandService service = JavaIntroduceVariableModCommandService.getInstance();
    if (service == null || !(findElementToExtract(descriptor.getPsiElement()) instanceof PsiExpression expression)) {
      return ModCommand.nop();
    }
    return service.introduceVariableCommand(ActionContext.from(descriptor), expression, getFamilyName());
  }

  private PsiElement findElementToExtract(PsiElement element) {
    final PsiElement parent = element.getParent();
    if (myOnQualifier) {
      if (parent instanceof PsiReferenceExpression ref) {
        return ref.getQualifierExpression();
      }
    }
    else {
      if (parent instanceof PsiReferenceExpression) {
        final PsiElement grandParent = parent.getParent();
        return grandParent instanceof PsiMethodCallExpression ? grandParent : parent;
      }
    }
    return element;
  }
}
