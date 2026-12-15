// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceVariable;

import com.intellij.java.JavaBundle;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.ModTriggerFeatureUsed;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiType;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.actions.IntroduceFunctionalVariableAction;
import com.intellij.refactoring.extractMethod.ExtractMethodHandler;
import com.intellij.refactoring.extractMethod.PrepareFailedException;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceParameter.IntroduceParameterHandler;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions;
import com.intellij.refactoring.introduceVariable.IntroduceFunctionalVariableHandler.MyExtractMethodProcessor;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.RenameMode;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.ToVariableContext;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.ToVariableContext.OccurrenceChoice;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.util.VariableData;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Introduce Functional Variable as a command on one file, with the answers of the extract method dialog given as values.
 * <p>
 * For example, for {@code a + 1} in
 * <pre>{@code
 * void f(int a) { int x = a + 1; }
 * }</pre>
 * with {@code a} passed and the interface {@code java.util.function.IntUnaryOperator}, the command changes the file to
 * <pre>{@code
 * void f(int a) { IntUnaryOperator intUnaryOperator = a1 -> a1 + 1; int x = intUnaryOperator.applyAsInt(a); }
 * }</pre>
 * and starts the rename of {@code intUnaryOperator}.
 *
 * @param range         the elements to extract, in the file
 * @param passFields    whether the fields used by the elements are passed as parameters
 * @param parameters    the parameters as the dialog leaves them, in its order; null: the dialog of the parameters is asked first
 * @param interfaceType the canonical text of the functional interface type, {@code null} to choose it first
 */
@ApiStatus.Internal
public record IntroduceFunctionalVariableModCommandAction(@NotNull TextRange range,
                                                          boolean passFields,
                                                          @Nullable List<Parameter> parameters,
                                                          @Nullable String interfaceType) implements ModCommandAction {
  /** The feature that the statistics get when the command has written its changes, as the id of a refactoring. */
  private static final @NonNls @NotNull String FEATURE_ID = "refactoring.introduceFunctionalVariable";

  /** Whether the fields that the elements use are passed, the checkbox of the dialog. */
  public static final @NotNull ModPlanOption<Boolean> PASS_FIELDS =
    ModPlanOption.bool("passFields", false, JavaRefactoringBundle.messagePointer("introduce.functional.variable.pass.fields.checkbox"));

  /**
   * The rows of the dialog: the key is the name of the input variable, the value the name of its parameter, chosen if it is passed as a
   * parameter, see {@link ModPlanOptionValues#withValue}. An input variable with no row is passed with its name.
   */
  public static final @NotNull ModPlanOption<String> PARAMETERS =
    ModPlanOption.text("parameters", "", RefactoringBundle.messagePointer("parameters.border.title"));

  /**
   * @param variableName    the name of the input variable of the elements that the parameter comes from
   * @param name            the chosen name of the parameter
   * @param passAsParameter whether the variable is a parameter
   */
  public record Parameter(@NotNull String variableName, @NotNull String name, boolean passAsParameter) {
  }

  @Override
  public @NotNull Presentation getPresentation(@NotNull ActionContext context) {
    return Presentation.of(getFamilyName());
  }

  @Override
  public @NotNull String getFamilyName() {
    return IntroduceFunctionalVariableAction.getRefactoringName();
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    if (interfaceType != null) {
      JavaIntroduceVariableModCommandService service = JavaIntroduceVariableModCommandService.getInstance();
      if (service == null) return ModCommand.nop();
      ToVariableContext analysis = new ToVariableContext.Available(null, List.of(new OccurrenceChoice(0, "", List.of())));
      String interfaceTypeText = interfaceType;
      return service.introduceVariableCommand(context, updater -> locate(updater, interfaceTypeText), analysis, getFamilyName(),
                                              RenameMode.TEMPLATE)
        .andThen(new ModTriggerFeatureUsed(FEATURE_ID));
    }
    PsiElement[] elements = ExtractMethodHandler.getElements(context.project(), context.file(), range);
    if (elements.length == 0) {
      return ModCommand.error(RefactoringBundle.getCannotRefactorMessage(
        RefactoringBundle.message("selected.block.should.represent.a.set.of.statements.or.an.expression")));
    }
    try {
      MyExtractMethodProcessor processor = IntroduceFunctionalVariableHandler.prepareProcessor(context.file(), elements);
      if (parameters != null) {
        processor.applyAnswers(passFields, parameters);
        return chooseInterface(context, elements[0], processor);
      }
      ModPlanOptionValues startValues = ModPlanOptionValues.EMPTY.with(PASS_FIELDS, passFields);
      ModPlanQuestion question = IntroduceFunctionalVariableHandler.createParametersQuestion(context.file(), range, processor.getInputVariables());
      if (question == null) {
        return withAnswers(processor, startValues).chooseInterface(context, elements[0], processor);
      }
      return ModPlanQuestion.askCommand(getFamilyName(), question, startValues, continueInFile(context, this::performWithAnswers));
    }
    catch (PrepareFailedException e) {
      return ModCommand.error(e.getMessage());
    }
  }

  /** @return the command after the answers of the dialog of the parameters; the elements are found and prepared again */
  private @NotNull ModCommand performWithAnswers(@NotNull ActionContext context, @NotNull ModPlanOptionValues answers) {
    PsiElement[] elements = ExtractMethodHandler.getElements(context.project(), context.file(), range);
    if (elements.length == 0) return ModCommand.nop();
    try {
      MyExtractMethodProcessor processor = IntroduceFunctionalVariableHandler.prepareProcessor(context.file(), elements);
      return withAnswers(processor, answers).chooseInterface(context, elements[0], processor);
    }
    catch (PrepareFailedException e) {
      return ModCommand.error(e.getMessage());
    }
  }

  /**
   * @return the action of the answers of the dialog of the parameters, which are applied to {@code processor} too. The fields are passed or
   * not first, so that the rows are read against the variables that the answer leaves, see {@link #readParameters}.
   */
  private @NotNull IntroduceFunctionalVariableModCommandAction withAnswers(@NotNull MyExtractMethodProcessor processor,
                                                                           @NotNull ModPlanOptionValues answers) {
    boolean answeredPassFields = answers.get(PASS_FIELDS);
    processor.getInputVariables().setPassFields(answeredPassFields);
    List<Parameter> answeredParameters = readParameters(answers, processor.getInputVariables().getInputVariables());
    processor.applyAnswers(answeredPassFields, answeredParameters);
    return new IntroduceFunctionalVariableModCommandAction(range, answeredPassFields, answeredParameters, null);
  }

  /**
   * @return the command that shows the conflicts of the variables the functional expression captures, then asks the functional interface
   * if several fit, see {@link IntroduceParameterHandler#createInterfaceChooser}, and introduces the variable of it
   */
  private @NotNull ModCommand chooseInterface(@NotNull ActionContext context, @NotNull PsiElement anchor,
                                              @NotNull MyExtractMethodProcessor processor) {
    PsiMethod emptyMethod = processor.generateEmptyMethod("name", anchor);
    Collection<? extends PsiType> types = IntroduceFunctionalVariableHandler.suggestFunctionalInterfaces(emptyMethod);
    if (types.isEmpty()) {
      return ModCommand.error(JavaBundle.message("introduce.functional.variable.nothing.found.message"));
    }
    ModPlanQuestion.Chooser<String> chooser = IntroduceParameterHandler.createInterfaceChooser(emptyMethod, types);
    ModCommand interfaceCommand = chooser == null
      ? withInterface(types.iterator().next().getCanonicalText()).perform(context)
      : ModPlanQuestion.askCommand(getFamilyName(), chooser, ModPlanOptionValues.EMPTY, continueInFile(
        context, (chosenContext, answers) -> withInterface(answers.get(ModPlanIntroduceParameterOptions.FUNCTIONAL_INTERFACE))
          .perform(chosenContext)));
    return ModCommand.showConflicts(processor.findCaptureConflicts(context.file())).andThen(interfaceCommand);
  }

  /**
   * @return the continuation of a question that runs {@code nextCommand} in the file of {@code context}, found again by a pointer: no PSI
   * lives across the question
   */
  private static @NotNull Function<ModPlanOptionValues, ModCommand> continueInFile(
    @NotNull ActionContext context, @NotNull BiFunction<ActionContext, ModPlanOptionValues, ModCommand> nextCommand) {
    Project project = context.project();
    SmartPsiElementPointer<PsiFile> filePointer = SmartPointerManager.createPointer(context.file());
    int offset = context.offset();
    TextRange selection = context.selection();
    return answers -> {
      PsiFile file = filePointer.getElement();
      if (file == null) return ModCommand.nop();
      return nextCommand.apply(new ActionContext(project, file, offset, selection, null), answers);
    };
  }

  /**
   * @return the parameters of {@code values}, see {@link #PARAMETERS}, in the order of the dialog, then the {@code inputVariables} that
   * have no row, passed with their names: the form of a client asks only the variables it shows, and passing the fields adds the fields.
   * A row of no input variable is left out.
   * <p>
   * For example, for {@code a - b} in {@code void foo(int a, int b) { int r = a - b; }}, the rows of {@code b}, then of {@code a} with the
   * name {@code first}, both chosen, give {@code Parameter("b", "b", true)} and {@code Parameter("a", "first", true)}, and the file
   * becomes
   * <pre>{@code
   * Comparator<Integer> integerComparator = (b1, first) -> first - b1;
   * int r = integerComparator.compare(b, a);
   * }</pre>
   */
  static @NotNull List<Parameter> readParameters(@NotNull ModPlanOptionValues values, @NotNull List<VariableData> inputVariables) {
    List<Parameter> result = new ArrayList<>();
    for (String line : values.answeredKeys(PARAMETERS)) {
      String variableName = StringUtil.notNullize(StringUtil.substringBefore(line, "\t"), line);
      VariableData variable = ContainerUtil.find(inputVariables, input -> variableName.equals(input.variable.getName()));
      if (variable != null) {
        String name = values.valueOf(PARAMETERS, variableName);
        result.add(new Parameter(variableName, StringUtil.isEmpty(name) ? variable.name : name, values.isChosen(PARAMETERS, variableName)));
      }
    }
    for (VariableData variable : inputVariables) {
      String variableName = variable.variable.getName();
      if (variableName != null && !ContainerUtil.exists(result, parameter -> parameter.variableName().equals(variableName))) {
        result.add(new Parameter(variableName, variable.name, true));
      }
    }
    return result;
  }

  /** @return {@code values} with the answers of the dialog, see {@link #PARAMETERS} */
  static @NotNull ModPlanOptionValues writeParameters(@NotNull ModPlanOptionValues values, boolean passFields,
                                                      @NotNull List<Parameter> parameters) {
    ModPlanOptionValues result = values.with(PASS_FIELDS, passFields).with(PARAMETERS, "");
    for (Parameter parameter : parameters) {
      result = result.withValue(PARAMETERS, parameter.variableName(), parameter.passAsParameter(), parameter.name());
    }
    return result;
  }

  private @NotNull IntroduceFunctionalVariableModCommandAction withInterface(@NotNull String interfaceTypeText) {
    return new IntroduceFunctionalVariableModCommandAction(range, passFields, parameters, interfaceTypeText);
  }

  /** Replaces the elements with {@code new Interface() {...}.method(arguments)} in the copy and finds the object it creates. */
  private @Nullable PsiExpression locate(@NotNull ModPsiUpdater updater, @NotNull String interfaceTypeText) {
    Project project = updater.getProject();
    PsiFile file = updater.getPsiFile();
    PsiElement[] elements = ExtractMethodHandler.getElements(project, file, range);
    if (elements.length == 0 || parameters == null) return null;
    MyExtractMethodProcessor processor;
    try {
      processor = IntroduceFunctionalVariableHandler.prepareProcessor(file, elements);
    }
    catch (PrepareFailedException e) {
      return null;
    }
    processor.applyAnswers(passFields, parameters);
    PsiType type = JavaPsiFacade.getElementFactory(project).createTypeFromText(interfaceTypeText, elements[0]);
    PsiMethodCallExpression call = IntroduceFunctionalVariableHandler.createReplacement(project, type, processor);
    PsiExpression qualifier = call.getMethodExpression().getQualifierExpression();
    if (qualifier != null) {
      qualifier.putUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL, true);
    }
    return qualifier;
  }
}
