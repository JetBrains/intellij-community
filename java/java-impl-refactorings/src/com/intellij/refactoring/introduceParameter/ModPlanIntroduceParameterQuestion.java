// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiType;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import javax.swing.JCheckBox;
import java.util.List;

/**
 * The questions of the dialog of {@link IntroduceParameterDialog}. The IDE shows that dialog, which the question builds again from the
 * pointers it keeps. A client without Swing, such as LSP, is asked nothing: the options take the values that the dialog starts with, see
 * {@link ModPlanIntroduceParameterRefactoring#findStartValues}, and the change ends with the inplace rename of the parameter, see
 * {@link ModPlanIntroduceParameterRefactoring#buildPlan}.
 */
@ApiStatus.Internal
final class ModPlanIntroduceParameterQuestion implements ModPlanQuestion.Custom {
  static final @NotNull @Unmodifiable List<ModPlanOption<?>> OPTIONS = List.of(
    ModPlanIntroduceParameterOptions.PARAMETER_NAME,
    ModPlanIntroduceParameterOptions.PARAMETER_TYPE,
    ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES,
    ModPlanIntroduceParameterOptions.DECLARE_FINAL,
    ModPlanIntroduceParameterOptions.GENERATE_DELEGATE,
    ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA,
    ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE,
    ModPlanIntroduceParameterOptions.USE_INITIALIZER,
    ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS,
    ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE);

  private final @NotNull SymbolPointer mySubject;
  private final @NotNull ModPlanOptionValues myStartValues;

  private ModPlanIntroduceParameterQuestion(@NotNull SymbolPointer subject, @NotNull ModPlanOptionValues startValues) {
    mySubject = subject;
    myStartValues = startValues;
  }

  /** @return the question of {@code request}; null if the option values answer it, or its expression is gone: the final step refuses it */
  static @Nullable ModPlanIntroduceParameterQuestion create(@NotNull ModPlanRequest request) {
    ModPlanOptionValues values = request.optionValues();
    if (areAllAnswered(values)) return null;
    ModPlanIntroduceParameterRefactoring.Located located = ModPlanIntroduceParameterRefactoring.Located.find(request);
    if (located == null) return null;
    return new ModPlanIntroduceParameterQuestion(request.subjects().getFirst(), ModPlanIntroduceParameterRefactoring.findStartValues(located, values));
  }

  @Override
  public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
    return OPTIONS;
  }

  @Override
  @RequiresEdt
  public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
    ModPlanIntroduceParameterRefactoring.Located located =
      ModPlanIntroduceParameterRefactoring.Located.find(new ModPlanRequest(project, List.of(mySubject), currentValues));
    if (located == null) return null;
    PsiMethod method = located.methodToReplaceIn();
    PsiExpression expression = located.expression();
    PsiLocalVariable localVariable = located.localVariable();
    ModPlanOptionValues startValues = withMissing(currentValues, myStartValues);
    IntroduceVariableBase.JavaReplaceChoice replaceChoice = ModPlanIntroduceParameterOptions.findReplaceChoice(
      project, startValues.get(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES));
    if (replaceChoice == null) return null;
    PsiExpression[] occurrences = located.findReplacedOccurrences(replaceChoice);
    String typeText = currentValues.get(ModPlanIntroduceParameterOptions.PARAMETER_TYPE);
    PsiType requestedType = null;
    if (!typeText.isEmpty()) {
      try {
        requestedType = JavaPsiFacade.getElementFactory(project).createTypeFromText(typeText, method);
      }
      catch (IncorrectOperationException ignored) {
      }
    }
    Ref<ModPlanOptionValues> answers = new Ref<>();
    IntroduceParameterDialog dialog = IntroduceParameterHandler.createDialog(
      method, located.methodToSearchFor(), expression, localVariable, occurrences, replaceChoice,
      IntroduceParameterProcessor.getInitializerType(requestedType, expression, localVariable),
      currentValues.has(ModPlanIntroduceParameterOptions.PARAMETER_NAME) ? currentValues.get(ModPlanIntroduceParameterOptions.PARAMETER_NAME) : null,
      ModPlanIntroduceParameterOptions.parseParametersToRemove(myStartValues.get(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE)),
      startValues.get(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE), okDialog -> {
        IntroduceParameterSettingsUI settings = okDialog.getSettingsUI();
        PsiType selectedType = okDialog.getSelectedType();
        JCheckBox convertToLambdaBox = okDialog.myCbCollapseToLambda;
        answers.set(currentValues
          .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, okDialog.getParameterName())
          .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, selectedType == null ? "" : selectedType.getCanonicalText())
          .with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, ModPlanIntroduceParameterOptions.formatReplaceChoice(okDialog.getReplaceChoice()))
          .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, okDialog.isDeclareFinal())
          .with(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE, settings.isGenerateDelegate())
          .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, convertToLambdaBox.isVisible() && convertToLambdaBox.isSelected())
          .with(ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE, localVariable != null && settings.isDeleteLocalVariable())
          .with(ModPlanIntroduceParameterOptions.USE_INITIALIZER, localVariable != null && settings.isUseInitializer())
          .with(ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS,
                ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters.ofLegacyValue(settings.getReplaceFieldsWithGetters()))
          .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE,
                ModPlanIntroduceParameterOptions.formatParametersToRemove(settings.getParametersToRemove()))
          .with(ModPlanRefactoring.PREVIEW, okDialog.isPreviewUsages()));
      });
    return dialog.showAndGet() ? answers.get() : null;
  }

  /** @return whether {@code values} answer every option of the question */
  static boolean areAllAnswered(@NotNull ModPlanOptionValues values) {
    return ContainerUtil.and(OPTIONS, values::has);
  }

  /** @return {@code values} with the value of {@code startValues} for each option of the question that {@code values} do not answer */
  static @NotNull ModPlanOptionValues withMissing(@NotNull ModPlanOptionValues values, @NotNull ModPlanOptionValues startValues) {
    ModPlanOptionValues result = values;
    for (ModPlanOption<?> option : OPTIONS) {
      if (!values.has(option)) {
        result = withValue(result, startValues, option);
      }
    }
    return result;
  }

  private static <T> @NotNull ModPlanOptionValues withValue(@NotNull ModPlanOptionValues values, @NotNull ModPlanOptionValues startValues,
                                                            @NotNull ModPlanOption<T> option) {
    return values.with(option, startValues.get(option));
  }
}
