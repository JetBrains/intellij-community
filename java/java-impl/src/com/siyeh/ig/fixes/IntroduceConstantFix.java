// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ig.fixes;

import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.introduceField.JavaIntroduceFieldModCommandService;
import com.intellij.refactoring.introduceField.JavaIntroduceFieldModCommandService.ToFieldContext;
import com.intellij.refactoring.introduceField.JavaIntroduceFieldModCommandService.ToFieldSite;
import org.jetbrains.annotations.NotNull;

public final class IntroduceConstantFix extends ModCommandQuickFix {

  @Override
  public @NotNull String getFamilyName() {
    return RefactoringBundle.message("introduce.constant.title");
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    JavaIntroduceFieldModCommandService service = JavaIntroduceFieldModCommandService.getInstance();
    if (service == null || !(descriptor.getPsiElement() instanceof PsiExpression expression)) return ModCommand.nop();
    SmartPsiElementPointer<PsiExpression> pointer = SmartPointerManager.createPointer(expression);
    ToFieldSite site = updater -> {
      PsiExpression original = pointer.getElement();
      return original == null
             ? new ToFieldContext.Error(JavaRefactoringBundle.message("selected.expression.cannot.be.extracted"))
             : service.getContext(updater.getWritable(original), true);
    };
    return service.introduceFieldCommand(ActionContext.from(descriptor), site, true, service.getContext(expression, true), getFamilyName());
  }
}
