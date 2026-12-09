// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.CommonBundle;
import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInspection.util.IntentionName;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.Presentation;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring;
import com.intellij.refactoring.modplan.ModPlanCommandAction;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * The quick fix that pulls a method up to a base class and makes it abstract, on the ModPlan engine. It asks nothing and shows the
 * conflicts, where the legacy fix showed none. It does not look at the registry key of the flow. See {@link ModPlanCommandAction} for the
 * differences from the legacy flow.
 * <p>
 * The fix keeps pointers and builds the {@link ModPlanCommandAction} each time it is shown or run. The key of the method holds its line
 * and column, and the text can change between the highlighting and the run. For example, the user adds a line above the method and
 * presses Alt+Enter before the next highlighting: the fix builds the key of the new line.
 */
final class ModPlanPullAsAbstractUpFix implements ModCommandAction {
  private final @NotNull SmartPsiElementPointer<PsiMethod> myMethod;
  private final @NotNull SmartPsiElementPointer<PsiClass> myTargetClass;
  private final @NotNull @IntentionName String myText;

  private ModPlanPullAsAbstractUpFix(@NotNull PsiMethod method, @NotNull PsiClass targetClass, @NotNull @IntentionName String text) {
    myMethod = SmartPointerManager.createPointer(method);
    myTargetClass = SmartPointerManager.createPointer(targetClass);
    myText = text;
  }

  /** @return the fix; null if the engine does not support the pull up of {@code method} to {@code targetClass} */
  @RequiresReadLock
  static @Nullable ModPlanPullAsAbstractUpFix create(@NotNull PsiMethod method,
                                                     @NotNull PsiClass targetClass,
                                                     @NotNull @IntentionName String text) {
    if (createAction(method, targetClass, text) == null) return null;
    return new ModPlanPullAsAbstractUpFix(method, targetClass, text);
  }

  /**
   * The request holds the answers that the dialog would give: the target class, the method as the only member, the method as abstract,
   * and the Javadoc as is. For example, the fix on {@code foo} pulls it up to the interface as an abstract method:
   * <pre>{@code
   * interface Int {}
   * class Impl implements Int { public void foo() {} }    // the fix on foo
   * // after: interface Int { void foo(); }
   * }</pre>
   *
   * @return the action of the engine for the current text; null if the method or the target is gone, or the engine refuses them
   */
  @RequiresReadLock
  private static @Nullable ModPlanCommandAction createAction(@NotNull PsiMethod method,
                                                             @NotNull PsiClass targetClass,
                                                             @NotNull @IntentionName String text) {
    PsiClass sourceClass = method.getContainingClass();
    if (sourceClass == null) return null;
    MemberInfo info = new MemberInfo(method);
    info.setChecked(true);
    info.setToAbstract(true);
    ModPlanOptionValues optionValues = ModPlanJavaPullUpOptions.createAnswers(
      ModPlanOptionValues.EMPTY, targetClass, List.of(info), ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS);
    if (optionValues == null) return null;
    ModPlanRequest request = new ModPlanRequest(method.getProject(), List.of(SymbolPointer.of(sourceClass)), optionValues);
    if (!ModPlanPullUpRefactoring.getInstance().isSupported(request)) return null;
    return new ModPlanCommandAction(ModPlanPullUpRefactoring.getInstance(), request, method, text) {
      @Override
      protected @NonNls @NotNull String getFeatureId() {
        return "refactoring.pull.up.fix";
      }
    };
  }

  private @Nullable ModPlanCommandAction createAction() {
    PsiMethod method = myMethod.getElement();
    PsiClass targetClass = myTargetClass.getElement();
    if (method == null || targetClass == null) return null;
    return createAction(method, targetClass, myText);
  }

  @Override
  public @NotNull String getFamilyName() {
    return CommonBundle.message("title.pull.up");
  }

  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    ModPlanCommandAction action = createAction();
    Presentation presentation = action == null ? null : action.getPresentation(context);
    return presentation == null ? null : presentation.withPriority(PriorityAction.Priority.HIGH);
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    ModPlanCommandAction action = createAction();
    return action == null ? ModCommand.nop() : action.perform(context);
  }

  @Override
  public @NotNull IntentionPreviewInfo generatePreview(@NotNull ActionContext context) {
    return new IntentionPreviewInfo.Html(HtmlChunk.text(myText));
  }
}
