// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.util.RefactoringHierarchyUtil;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.refactoring.util.classMembers.MemberInfoStorage;
import com.intellij.usageView.UsageViewUtil;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The question of the interactive Java pull up: the target class and the members. It shows the dialog of the legacy flow,
 * {@link PullUpDialog}, and its answers are the options {@link ModPlanPullUpOptions#TARGET_CLASS}, {@link ModPlanPullUpOptions#MEMBERS},
 * {@link ModPlanPullUpOptions#ABSTRACT_MEMBERS}, {@link ModPlanJavaPullUpOptions#DOC_COMMENT_POLICY} and
 * {@link ModPlanRefactoring#PREVIEW}. The members that the dialog starts with selected are the keys in
 * {@link ModPlanPullUpOptions#PRESELECTED_MEMBERS}; the option does not answer the question.
 * <p>
 * The question keeps only a pointer to the source class. {@link #fallback()} builds the form from it when a product without the dialog
 * asks the question, so an answered request does not read the members and the base classes.
 */
final class JavaPullUpQuestion implements ModPlanQuestion.Custom {
  private final @NotNull SymbolPointer mySourceClass;

  JavaPullUpQuestion(@NotNull PsiClass sourceClass) {
    mySourceClass = SymbolPointer.of(sourceClass);
  }

  @Override
  public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
    return List.of(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS, ModPlanPullUpOptions.ABSTRACT_MEMBERS,
                   ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY, ModPlanRefactoring.PREVIEW);
  }

  /** The abstract members, the Javadoc choice and the preview have a default, so the target class and the members answer the question. */
  @Override
  public boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
    return currentValues.has(ModPlanPullUpOptions.TARGET_CLASS) && currentValues.has(ModPlanPullUpOptions.MEMBERS);
  }

  @RequiresEdt
  @Override
  public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
    if (!(mySourceClass.element() instanceof PsiClass sourceClass)) return null;
    List<PsiClass> bases = RefactoringHierarchyUtil.createBasesList(sourceClass, false, true);
    if (bases.isEmpty()) return null;
    MemberInfoStorage storage = JavaPullUpHandler.createMemberInfoStorage(sourceClass);
    Set<String> preselectedKeys = new HashSet<>(currentValues.get(ModPlanPullUpOptions.PRESELECTED_MEMBERS).lines().toList());
    for (MemberInfo info : storage.getClassMemberInfos(sourceClass)) {
      if (preselectedKeys.contains(ModPlanJavaPullUpOptions.createMemberInfoKey(info))) info.setChecked(true);
    }
    AnswerDialog dialog = new AnswerDialog(project, sourceClass, bases, storage);
    if (!dialog.showAndGet()) return null;
    return dialog.createAnswers(currentValues);
  }

  /**
   * The base classes in a dropdown, a checkbox for each member, and the Javadoc choice in a dropdown. The checkbox of a method that can
   * become abstract holds the checkbox "Make abstract". The form starts as the dialog does: the nearest base class, the members at the caret, and the stored Javadoc choice. It does not
   * disable the members that the chosen target class cannot take, as the dialog does.
   * <p>
   * For example, the caret is on {@code bar}:
   * <pre>{@code
   * class Base {}
   * class Middle extends Base {}
   * class Source extends Middle { void foo() {} void bar() {} }
   * // the form starts with: the target class Middle, the members [bar], the Javadoc choice AS_IS
   * }</pre>
   */
  @Override
  public @Nullable Form fallback() {
    return mySourceClass.element() instanceof PsiClass sourceClass ? createFallback(sourceClass) : null;
  }

  private static @Nullable Form createFallback(@NotNull PsiClass sourceClass) {
    List<PsiClass> bases = RefactoringHierarchyUtil.createBasesList(sourceClass, false, true);
    @SuppressWarnings("DialogTitleCapitalization")
    String abstractLabel = RefactoringBundle.message("make.abstract");
    List<String> memberKeys = new ArrayList<>();
    List<OptRegularComponent> memberCheckboxes = new ArrayList<>();
    List<KeyCheckbox> keyCheckboxes = new ArrayList<>();
    boolean hasAbstractCheckbox = false;
    for (MemberInfo info : JavaPullUpHandler.createMemberInfoStorage(sourceClass).getClassMemberInfos(sourceClass)) {
      String key = ModPlanJavaPullUpOptions.createMemberInfoKey(info);
      if (key == null) continue;
      memberKeys.add(key);
      // Only a method with a body that it can lose can become abstract, as the "Make abstract" column of the dialog allows:
      //   void foo() {}             // a checkbox
      //   abstract void bar();      // no checkbox: it is abstract already
      //   static void baz() {}      // no checkbox: a static method cannot be abstract
      //   record R(int x) {}        // no checkbox for x(): the implicit accessor always goes up as abstract
      boolean canBeAbstract = info.getMember() instanceof PsiMethod method &&
                              !(method instanceof LightRecordMethod) &&
                              !method.isConstructor() &&
                              !method.hasModifierProperty(PsiModifier.ABSTRACT) &&
                              !method.hasModifierProperty(PsiModifier.STATIC);
      List<OptRegularComponent> children = new ArrayList<>();
      if (canBeAbstract) {
        children.add(Form.keyCheckbox(keyCheckboxes, ModPlanPullUpOptions.ABSTRACT_MEMBERS, key, abstractLabel));
        hasAbstractCheckbox = true;
      }
      @SuppressWarnings("HardCodedStringLiteral")
      String label = info.getDisplayName();
      memberCheckboxes.add(Form.keyCheckbox(keyCheckboxes, ModPlanPullUpOptions.MEMBERS, key, label,
                                             children.toArray(new OptRegularComponent[0])));
    }
    if (bases.isEmpty() || memberKeys.isEmpty()) return null;

    List<OptDropdown.Option> targets = new ArrayList<>();
    for (PsiClass base : bases) {
      String value = ModPlanJavaPullUpOptions.createTargetValue(base);
      if (value == null) continue;
      targets.add(OptPane.option(value, Objects.requireNonNullElse(base.getQualifiedName(), String.valueOf(base.getName()))));
    }
    if (targets.isEmpty()) return null;

    List<ModPlanOption<?>> options = new ArrayList<>(List.of(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS));
    List<OptRegularComponent> controls = new ArrayList<>();
    controls.add(OptPane.dropdown(ModPlanPullUpOptions.TARGET_CLASS.getId(),
                                  RefactoringBundle.message("pull.up.members.to", UsageViewUtil.getLongName(sourceClass)),
                                  targets.toArray(new OptDropdown.Option[0])));
    controls.add(OptPane.group(RefactoringBundle.message("members.to.be.pulled.up"),
                               memberCheckboxes.toArray(new OptRegularComponent[0])));
    if (hasAbstractCheckbox) {
      options.add(ModPlanPullUpOptions.ABSTRACT_MEMBERS);
    }
    options.add(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY);
    ModPlanOption<ModPlanJavaPullUpOptions.DocCommentChoice> docCommentPolicy = ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY;
    controls.add(OptPane.dropdown(docCommentPolicy.getId(), JavaRefactoringBundle.message("javadoc.for.abstracts"),
                                  ModPlanJavaPullUpOptions.DocCommentChoice.class,
                                  choice -> Objects.requireNonNull(docCommentPolicy.getValueText()).apply(choice)));

    PsiClass nearestBase = RefactoringHierarchyUtil.getNearestBaseClass(sourceClass, false);
    String nearestTarget = nearestBase == null ? null : ModPlanJavaPullUpOptions.createTargetValue(nearestBase);
    return new Form(OptPane.pane(controls.toArray(new OptRegularComponent[0])), options,
                    new StartValues(nearestTarget, memberKeys), keyCheckboxes);
  }

  /**
   * The start values of the fallback form: the same as the start state of the dialog. A value that the request already has stays. For
   * example, with the caret on {@code bar} of {@code class Source extends Middle { void foo() {} void bar() {} }}, the form lists
   * {@code foo} and {@code bar}, and only {@code bar} is chosen.
   */
  private static final class StartValues implements Storage {
    private final @Nullable String myTarget;
    private final @NotNull List<String> myMemberKeys;

    private StartValues(@Nullable String target, @NotNull List<String> memberKeys) {
      myTarget = target;
      myMemberKeys = memberKeys;
    }

    @Override
    public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
      ModPlanOptionValues values = optionValues;
      if (myTarget != null && !values.has(ModPlanPullUpOptions.TARGET_CLASS)) {
        values = values.with(ModPlanPullUpOptions.TARGET_CLASS, myTarget);
      }
      if (!values.has(ModPlanPullUpOptions.MEMBERS)) {
        List<String> preselectedKeys = values.get(ModPlanPullUpOptions.PRESELECTED_MEMBERS).lines().toList();
        values = values.withChosenKeys(ModPlanPullUpOptions.MEMBERS, myMemberKeys,
                                       myMemberKeys.stream().filter(preselectedKeys::contains).toList());
      }
      if (!values.has(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY)) {
        int policy = JavaRefactoringSettings.getInstance().PULL_UP_MEMBERS_JAVADOC;
        values = values.with(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY, ModPlanJavaPullUpOptions.DocCommentChoice.fromPolicy(policy));
      }
      return values;
    }

    @Override
    public void store(@NotNull ModPlanOptionValues answers) {
      JavaRefactoringSettings.getInstance().PULL_UP_MEMBERS_JAVADOC =
        answers.get(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY).toPolicy().getJavaDocPolicy();
    }
  }

  /**
   * The legacy dialog. Its Refactor and Preview buttons run {@code doAction} as before: it stores the Javadoc setting and the usage
   * statistics of the target class. The dialog only keeps the answers instead of running the processor and the conflicts check, which
   * the flow does after the question.
   */
  private static final class AnswerDialog extends PullUpDialog {
    private boolean myPreviewUsages;

    private AnswerDialog(@NotNull Project project,
                         @NotNull PsiClass sourceClass,
                         @NotNull List<PsiClass> bases,
                         @NotNull MemberInfoStorage storage) {
      super(project, sourceClass, bases, storage, _ -> true);
    }

    @Override
    protected void invokeRefactoring(BaseRefactoringProcessor processor) {
      myPreviewUsages = isPreviewUsages();
    }

    private @Nullable ModPlanOptionValues createAnswers(@NotNull ModPlanOptionValues currentValues) {
      PsiClass targetClass = getSuperClass();
      if (targetClass == null) return null;
      ModPlanOptionValues answers = ModPlanJavaPullUpOptions.createAnswers(
        currentValues, targetClass, getSelectedMemberInfos(), ModPlanJavaPullUpOptions.DocCommentChoice.fromPolicy(getJavaDocPolicy()));
      return answers == null ? null : answers.with(ModPlanRefactoring.PREVIEW, myPreviewUsages);
    }
  }
}
