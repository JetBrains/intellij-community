// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.generation.actions;

import com.intellij.codeInsight.CodeInsightActionHandler;
import com.intellij.codeInsight.actions.CodeInsightAction;
import com.intellij.lang.ContextAwareActionHandler;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public abstract class BaseGenerateAction extends CodeInsightAction implements GenerateActionPopupTemplateInjector {
  private final CodeInsightActionHandler myHandler;

  protected BaseGenerateAction(CodeInsightActionHandler handler) {
    myHandler = handler;
  }

  @Override
  protected void update(@NotNull Presentation presentation,
                        @NotNull Project project,
                        @NotNull Editor editor,
                        @NotNull PsiFile psiFile,
                        @NotNull DataContext dataContext,
                        @Nullable String actionPlace) {
    super.update(presentation, project, editor, psiFile, dataContext, actionPlace);
    if (myHandler instanceof ContextAwareActionHandler && presentation.isEnabled()) {
      presentation.setEnabled(((ContextAwareActionHandler)myHandler).isAvailableForQuickList(editor, psiFile, dataContext));
    }
  }

  @Override
  protected void update(@NotNull Presentation presentation, @NotNull Project project, @NotNull Editor editor, @NotNull PsiFile psiFile) {
    presentation.setEnabledAndVisible(isValidForFile(project, editor, psiFile));
  }

  /**
   * @return true when Alt+Insert runs the ModCommand actions of the Java Generate items instead of their legacy handlers
   */
  @ApiStatus.Internal
  public static boolean isModCommandEnabled() {
    return Registry.is("java.generate.modcommand");
  }

  @Override
  public @Nullable AnAction createEditTemplateAction(DataContext dataContext) {
    return null;
  }

  /**
   * @return the handler of the legacy action, or a handler that performs {@link #getModCommandAction()} when it is enabled and not null
   */
  @Override
  protected final @NotNull CodeInsightActionHandler getHandler() {
    ModCommandAction action = isModCommandEnabled() ? getModCommandAction() : null;
    if (action == null) return myHandler;
    return new CodeInsightActionHandler() {
      @Override
      public boolean startInWriteAction() {
        return false;
      }

      @Override
      public void invoke(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile psiFile) {
        ActionContext context = ActionContext.from(editor, psiFile);
        ModCommandExecutor.executeInteractively(context, action.getFamilyName(), editor, () -> action.perform(context));
      }
    };
  }

  protected @Nullable PsiClass getTargetClass (Editor editor, PsiFile file) {
    int offset = editor.getCaretModel().getOffset();
    PsiElement element = file.findElementAt(offset);
    if (element == null) return null;
    final PsiClass target = PsiTreeUtil.getParentOfType(element, PsiClass.class);
    return target instanceof SyntheticElement ? null : target;
  }

  @Override
  protected boolean isValidForFile(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile psiFile) {
    if (!(psiFile instanceof PsiJavaFile)) return false;
    if (psiFile instanceof PsiCompiledElement) return false;

    PsiClass targetClass = getTargetClass(editor, psiFile);
    return targetClass != null && isValidForClass(targetClass);
  }

  protected boolean isValidForClass(final PsiClass targetClass) {
    return !targetClass.isInterface();
  }
}
